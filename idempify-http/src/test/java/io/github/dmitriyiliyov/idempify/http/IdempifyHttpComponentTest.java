package io.github.dmitriyiliyov.idempify.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dmitriyiliyov.idempify.core.*;
import io.github.dmitriyiliyov.idempify.core.config.IdempifyDefaults;
import io.github.dmitriyiliyov.idempify.core.conflict.OperationInProgressException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.DefaultFingerprintMatcher;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMatcher;
import io.github.dmitriyiliyov.idempify.core.fingerprint.RawHashingFingerprintPolicy;
import io.github.dmitriyiliyov.idempify.core.fingerprint.ThrowingEmptyBodyFallback;
import io.github.dmitriyiliyov.idempify.core.request.RequestContext;
import io.github.dmitriyiliyov.idempify.core.request.RequestContextProvider;
import io.github.dmitriyiliyov.idempify.core.request.RequestType;
import io.github.dmitriyiliyov.idempify.core.response.*;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.server.RequestPath;
import org.springframework.lang.NonNull;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.view.json.MappingJackson2JsonView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Drives the module as it is wired by its own auto-configuration: a real {@code RequestMappingHandlerMapping}
 * behind a real registry, matcher, key extractor and filter, in front of a real {@code DispatcherServlet}.
 * <p>
 * Only what belongs to the core is stood in for - the {@code ResponseManager} that keeps the response on the
 * operation's record and the {@code OperationMetadataManager} that decides the effective settings of a call
 * site.
 */
class IdempifyHttpComponentTest {

    private static final String HEADER_NAME = IdempifyDefaults.HEADER_NAME;
    private static final UUID KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final String BODY = "{\"amount\":10}";
    private static final String OTHER_BODY = "{\"amount\":9000}";
    private static final Instant NOW = Instant.parse("2026-08-09T12:00:00Z");
    /**
     * How long the record of a completed operation lives. The stand-in manager hands it to every call site
     * that names no ttl of its own, the way resolved metadata does.
     */
    private static final Duration OPERATION_TTL = Duration.ofHours(24);
    private static final String OWN_HEADER_NAME = "X-Payment-Key";
    private static final String SWALLOWED_AFTER_COMMIT_PATH = "/payments/swallowed-after-commit";

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mockMvc;
    private RecordingResponseManager responseManager;
    private PaymentController controller;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebMvcConfiguration.class, CoreConfiguration.class, IdempifyHttpAutoConfiguration.class);
        context.refresh();

        responseManager = context.getBean(RecordingResponseManager.class);
        controller = context.getBean(PaymentController.class);
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(operationResponseFilter())
                .addFilter(new FailureAnsweringFilter(), SWALLOWED_AFTER_COMMIT_PATH)
                .build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    @DisplayName("CT request when the endpoint is idempotent and the key is new should reach the handler and record its response")
    void request_whenEndpointIsIdempotentAndKeyIsNew_shouldReachHandlerAndRecordItsResponse() throws Exception {
        // when
        mockMvc.perform(payment(KEY))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"paid\":10}"));

        // then
        assertThat(controller.payCalls).isEqualTo(1);
        assertThat(responseManager.storage).containsKey(KEY);
    }

    @Test
    @DisplayName("CT request when the same key comes back should be answered from the record without reaching the handler")
    void request_whenSameKeyComesBack_shouldBeAnsweredFromRecordWithoutReachingHandler() throws Exception {
        // given
        mockMvc.perform(payment(KEY));

        // when
        mockMvc.perform(payment(KEY))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"paid\":10}"));

        // then
        assertThat(controller.payCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("CT request when another key comes should reach the handler again")
    void request_whenAnotherKeyComes_shouldReachHandlerAgain() throws Exception {
        // given
        mockMvc.perform(payment(KEY));

        // when
        mockMvc.perform(payment(UUID.randomUUID())).andExpect(status().isCreated());

        // then
        assertThat(controller.payCalls).isEqualTo(2);
    }

    @Test
    @DisplayName("CT request when the endpoint is not idempotent should never be recorded")
    void request_whenEndpointIsNotIdempotent_shouldNeverBeRecorded() throws Exception {
        // when
        mockMvc.perform(post("/refunds").header(HEADER_NAME, KEY.toString())).andExpect(status().isOk());
        mockMvc.perform(post("/refunds").header(HEADER_NAME, KEY.toString())).andExpect(status().isOk());

        // then
        assertThat(controller.refundCalls).isEqualTo(2);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the call site takes its key from an expression should reach the handler however often the same header comes")
    void request_whenCallSiteTakesKeyFromExpression_shouldReachHandlerHoweverOftenSameHeaderComes() throws Exception {
        // when
        mockMvc.perform(post("/payments/1/by-expression").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk());
        mockMvc.perform(post("/payments/2/by-expression").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk());

        // then
        assertThat(controller.expressionKeyedCalls)
                .describedAs("the key of the operation is the path variable, so one header must not replay another call")
                .isEqualTo(2);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the idempotency key header is missing should be left to the aspect and not recorded")
    void request_whenIdempotencyKeyHeaderIsMissing_shouldBeLeftToAspectAndNotRecorded() throws Exception {
        // when
        mockMvc.perform(post("/payments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/payments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());

        // then
        assertThat(controller.payCalls).isEqualTo(2);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the idempotency key is not a uuid should be left to the aspect and not recorded")
    void request_whenIdempotencyKeyIsNotUuid_shouldBeLeftToAspectAndNotRecorded() throws Exception {
        // when
        mockMvc.perform(post("/payments")
                        .header(HEADER_NAME, "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isCreated());

        // then
        assertThat(controller.payCalls).isEqualTo(1);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the idempotency key header comes twice should be left to the aspect and not recorded")
    void request_whenIdempotencyKeyHeaderComesTwice_shouldBeLeftToAspectAndNotRecorded() throws Exception {
        // when
        mockMvc.perform(post("/payments")
                        .header(HEADER_NAME, KEY.toString())
                        .header(HEADER_NAME, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isCreated());

        // then
        assertThat(controller.payCalls).isEqualTo(1);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the endpoint pattern is templated should be matched and recorded under its key")
    void request_whenEndpointPatternIsTemplated_shouldBeMatchedAndRecordedUnderItsKey() throws Exception {
        // given
        mockMvc.perform(post("/orders/42/pay").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string("paid:42"));

        // when
        mockMvc.perform(post("/orders/42/pay").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string("paid:42"));

        // then
        assertThat(controller.orderPayCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("CT request when the endpoint uses fingerprint should still hand the body to the handler")
    void request_whenEndpointUsesFingerprint_shouldStillHandBodyToHandler() throws Exception {
        // when
        mockMvc.perform(payment(KEY)).andExpect(status().isCreated());

        // then
        assertThat(controller.lastPayBody).isEqualTo(BODY);
    }

    @Test
    @DisplayName("CT request when the handler answers 4xx should replay it without reaching the handler again")
    void request_whenHandlerAnswers4xx_shouldReplayItWithoutReachingHandler() throws Exception {
        // given
        mockMvc.perform(post("/payments/rejected").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isBadRequest());

        // when
        mockMvc.perform(post("/payments/rejected").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("rejected"));

        // then
        assertThat(controller.rejectedCalls).isEqualTo(1);
        assertThat(responseManager.storage).containsKey(KEY);
    }

    @Test
    @DisplayName("CT request when the same key comes back with another body should be rejected as key reuse")
    void request_whenSameKeyComesBackWithAnotherBody_shouldBeRejectedAsKeyReuse() throws Exception {
        // given
        mockMvc.perform(payment(KEY)).andExpect(status().isCreated());

        // when
        mockMvc.perform(post("/payments")
                        .header(HEADER_NAME, KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(OTHER_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDEMPOTENCY_KEY_REUSE.toString()))
                .andExpect(jsonPath("$.instance").value("/payments"))
                .andExpect(jsonPath("$.idempotencyKey").value(KEY.toString()));

        // then
        assertThat(controller.payCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("CT request when the same key comes back with the same body should be replayed and not rejected")
    void request_whenSameKeyComesBackWithSameBody_shouldBeReplayedAndNotRejected() throws Exception {
        // given
        mockMvc.perform(payment(KEY)).andExpect(status().isCreated());

        // when
        mockMvc.perform(payment(KEY))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"paid\":10}"));

        // then
        assertThat(controller.payCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("CT request when the handler reports a conflict should not leave that answer on the record")
    void request_whenHandlerReportsConflict_shouldNotLeaveThatAnswerOnRecord() throws Exception {
        // given
        mockMvc.perform(post("/payments/conflicting").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isConflict());

        // when
        mockMvc.perform(post("/payments/conflicting").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isConflict());

        // then
        assertThat(responseManager.storage).isEmpty();
        assertThat(controller.conflictingCalls).isEqualTo(2);
    }

    @Test
    @DisplayName("CT request when the handler throws should leave nothing on the record for the next attempt")
    void request_whenHandlerThrows_shouldLeaveNothingOnRecordForNextAttempt() {
        // when / then
        assertThatThrownBy(() -> mockMvc.perform(post("/payments/broken").header(HEADER_NAME, KEY.toString())))
                .hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when a failure after the recorded operation reaches no resolver should leave nothing on record")
    void request_whenFailureAfterRecordedOperationReachesNoResolver_shouldLeaveNothingOnRecord() {
        // when / then
        assertThatThrownBy(() -> mockMvc.perform(
                post("/payments/failing-after-commit").header(HEADER_NAME, KEY.toString())
        )).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the advice answers a failure of the recorded operation should not record that answer")
    void request_whenAdviceAnswersFailureOfRecordedOperation_shouldNotRecordThatAnswer() throws Exception {
        // when
        mockMvc.perform(post("/payments/conflicting-after-commit").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isConflict());

        // then
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when a view answers a failure of the recorded operation should not record that answer")
    void request_whenViewAnswersFailureOfRecordedOperation_shouldNotRecordThatAnswer() throws Exception {
        // when
        mockMvc.perform(post("/payments/failing-into-view").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value(ViewRenderingExceptionResolver.ERROR));

        // then
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when a filter nearer the servlet answers a failure of the recorded operation should not record that answer")
    void request_whenFilterNearerServletAnswersFailureOfRecordedOperation_shouldNotRecordThatAnswer() throws Exception {
        // when
        mockMvc.perform(post(SWALLOWED_AFTER_COMMIT_PATH).header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(FailureAnsweringFilter.BODY));

        // then
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when rendering fails after the recorded operation should not record the failure as its answer")
    void request_whenRenderingFailsAfterRecordedOperation_shouldNotRecordFailureAsItsAnswer() throws Exception {
        // when
        mockMvc.perform(post("/payments/unrenderable").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isInternalServerError());

        // then
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the operation's failure is kept should record its answer and replay it without reaching the handler")
    void request_whenFailureOfOperationIsKept_shouldRecordItsAnswerAndReplayItWithoutReachingHandler() throws Exception {
        // given
        responseManager.keepFailure(KEY, PaymentDeclinedException.class);
        mockMvc.perform(post("/payments/declined").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isPaymentRequired());

        // when
        mockMvc.perform(post("/payments/declined").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isPaymentRequired())
                .andExpect(content().string("declined"));

        // then
        assertThat(controller.declinedCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("CT request when the kept failure lost its answer should fill the record from the replay and serve the next repeat from it")
    void request_whenKeptFailureLostItsAnswer_shouldFillRecordFromReplayAndServeNextRepeatFromIt() throws Exception {
        // given
        responseManager.keepFailure(KEY, PaymentDeclinedException.class);
        mockMvc.perform(post("/payments/declined").header(HEADER_NAME, KEY.toString()));
        responseManager.storage.remove(KEY);
        mockMvc.perform(post("/payments/declined").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isPaymentRequired());

        // when
        mockMvc.perform(post("/payments/declined").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isPaymentRequired())
                .andExpect(content().string("declined"));

        // then
        assertThat(controller.declinedCalls).isEqualTo(2);
    }

    @Test
    @DisplayName("CT request when the kept failure is an Error the servlet wraps should record its answer all the same")
    void request_whenKeptFailureIsErrorServletWraps_shouldRecordItsAnswerAllTheSame() throws Exception {
        // given
        responseManager.keepFailure(KEY, AssertionError.class);

        // when
        mockMvc.perform(post("/payments/failing-with-error").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isInternalServerError());

        // then
        assertThat(responseManager.storage).containsOnlyKeys(KEY);
        assertThat(responseManager.storage.get(KEY).getStatus()).isEqualTo(500);
        assertThat(responseManager.storage.get(KEY).getBody()).asString(StandardCharsets.UTF_8).isEqualTo("broken");
    }

    @Test
    @DisplayName("CT request when a view answers the kept failure should record what it rendered")
    void request_whenViewAnswersKeptFailure_shouldRecordWhatItRendered() throws Exception {
        // given
        responseManager.keepFailure(KEY, ViewAnsweredFailure.class);

        // when
        mockMvc.perform(post("/payments/failing-into-view").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isServiceUnavailable());

        // then
        assertThat(responseManager.storage).containsOnlyKeys(KEY);
        assertThat(responseManager.storage.get(KEY).getStatus()).isEqualTo(503);
        assertThat(responseManager.storage.get(KEY).getBody()).asString(StandardCharsets.UTF_8)
                .contains(ViewRenderingExceptionResolver.ERROR);
    }

    @Test
    @DisplayName("CT request when the core replays an operation whose record has no response should write that answer onto the record")
    void request_whenCoreReplaysOperationWhoseRecordHasNoResponse_shouldWriteThatAnswerOntoRecord() throws Exception {
        // when
        mockMvc.perform(post("/payments/replayed").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string("replayed"));

        // then
        assertThat(responseManager.storage).containsOnlyKeys(KEY);
        assertThat(responseManager.storage.get(KEY).getStatus()).isEqualTo(200);
        assertThat(responseManager.storage.get(KEY).getBody()).asString(StandardCharsets.UTF_8).isEqualTo("replayed");
    }

    @Test
    @DisplayName("CT request when the handler reports a conflict should be answered by the advice as a problem")
    void request_whenHandlerReportsConflict_shouldBeAnsweredByAdviceAsProblem() throws Exception {
        // when / then
        mockMvc.perform(post("/payments/conflicting").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value(ProblemTypes.OPERATION_IN_PROCESS.toString()))
                .andExpect(jsonPath("$.instance").value("/payments/conflicting"));
    }

    @Test
    @DisplayName("CT request when the fingerprint policy rejects the request should be answered by the filter before the servlet")
    void request_whenFingerprintPolicyRejectsRequest_shouldBeAnsweredByFilterBeforeServlet() throws Exception {
        // when / then
        mockMvc.perform(post("/payments").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value(ProblemTypes.FINGERPRINT_POLICY_BROKEN.toString()))
                .andExpect(jsonPath("$.instance").value("/payments"))
                .andExpect(jsonPath("$.idempotencyKey").value(KEY.toString()));

        assertThat(controller.payCalls).isZero();
        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the core rejects the idempotency key should be answered by the advice as a problem")
    void request_whenCoreRejectsIdempotencyKey_shouldBeAnsweredByAdviceAsProblem() throws Exception {
        // when / then
        mockMvc.perform(post("/payments/unkeyed").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value(ProblemTypes.INVALID_IDEMPOTENCY_KEY.toString()))
                .andExpect(jsonPath("$.instance").value("/payments/unkeyed"));

        assertThat(responseManager.storage).isEmpty();
    }

    @Test
    @DisplayName("CT request when the core asks for the request context should get the one of the current request")
    void request_whenCoreAsksForRequestContext_shouldGetOneOfCurrentRequest() throws Exception {
        // when / then
        mockMvc.perform(post("/refunds").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk());

        assertThat(controller.lastRefundContext.getRequestType()).isEqualTo(RequestType.HTTP);
        assertThat(controller.lastRefundContext.getMethod()).isEqualTo("POST");
        assertThat(controller.lastRefundContext.getPath()).isEqualTo("/refunds");
        assertThat(controller.lastRefundContext.getHeader(HEADER_NAME)).isEqualTo(KEY.toString());
    }

    @Test
    @DisplayName("CT request when the handler asks for the idempotency key should hand it the key the response is recorded under")
    void request_whenHandlerAsksForIdempotencyKey_shouldHandItKeyResponseIsRecordedUnder() throws Exception {
        // when
        mockMvc.perform(post("/payments/keyed").header(HEADER_NAME, KEY.toString()))
                .andExpect(status().isOk());

        // then
        assertThat(controller.lastIdempotencyKey).isEqualTo(KEY);
        assertThat(responseManager.storage).containsOnlyKeys(KEY);
    }

    @Test
    @DisplayName("CT request when the call site names its own header should hand the handler the key from that header")
    void request_whenCallSiteNamesItsOwnHeader_shouldHandHandlerKeyFromThatHeader() throws Exception {
        // when
        mockMvc.perform(post("/payments/keyed-by-own-header")
                        .header(OWN_HEADER_NAME, KEY.toString())
                        .header(HEADER_NAME, UUID.randomUUID().toString()))
                .andExpect(status().isOk());

        // then
        assertThat(controller.lastIdempotencyKey).isEqualTo(KEY);
    }

    @Test
    @DisplayName("CT request when the handler asks for the idempotency key and none is sent should be answered as a problem")
    void request_whenHandlerAsksForIdempotencyKeyAndNoneIsSent_shouldBeAnsweredAsProblem() throws Exception {
        // when / then
        mockMvc.perform(post("/payments/keyed"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.INVALID_IDEMPOTENCY_KEY.toString()));

        assertThat(controller.keyedCalls).isZero();
    }

    @Test
    @DisplayName("CT request when the handler asks for the idempotency key and two are sent should be answered as a problem")
    void request_whenHandlerAsksForIdempotencyKeyAndTwoAreSent_shouldBeAnsweredAsProblem() throws Exception {
        // when / then
        mockMvc.perform(post("/payments/keyed")
                        .header(HEADER_NAME, KEY.toString())
                        .header(HEADER_NAME, UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.INVALID_IDEMPOTENCY_KEY.toString()));

        assertThat(controller.keyedCalls).isZero();
    }

    @Test
    @DisplayName("CT application when the handler asks for a header key but takes it from an expression should refuse to start")
    void application_whenHandlerAsksForHeaderKeyButTakesItFromExpression_shouldRefuseToStart() {
        // given
        try (AnnotationConfigWebApplicationContext misconfigured = new AnnotationConfigWebApplicationContext()) {
            misconfigured.setServletContext(new MockServletContext());
            misconfigured.register(
                    WebMvcConfiguration.class,
                    CoreConfiguration.class,
                    IdempifyHttpAutoConfiguration.class,
                    ExpressionKeyedController.class
            );

            // when / then
            assertThatThrownBy(misconfigured::refresh)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("comes from the expression '#id', not from a header");
        }
    }

    @Test
    @DisplayName("CT context when the module is auto-configured should put the response filter in front of the servlet")
    void context_whenModuleIsAutoConfigured_shouldPutResponseFilterInFrontOfServlet() {
        assertThat(operationResponseFilter()).isInstanceOf(OperationResponseFilter.class);

        IdempotentHandlerRegistry registry = context.getBean(IdempotentHandlerRegistry.class);
        assertThat(List.of("/payments", "/orders/42/pay", "/payments/rejected",
                        "/payments/conflicting", "/payments/broken", "/payments/replayed", "/payments/unkeyed"))
                .allSatisfy(path -> assertThat(registry.getHandlerMethod("POST", RequestPath.parse(path, null)))
                        .isNotNull());
        assertThat(registry.getHandlerMethod("POST", RequestPath.parse("/refunds", null))).isNull();
        assertThat(registry.getHandlerMethod("PUT", RequestPath.parse("/payments", null))).isNull();
    }

    private Filter operationResponseFilter() {
        return context.getBean(FilterRegistrationBean.class).getFilter();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder payment(UUID key) {
        return post("/payments")
                .header(HEADER_NAME, key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class WebMvcConfiguration implements WebMvcConfigurer {

        private final ObjectProvider<ResponseStateChannel> channel;
        private final ObjectProvider<RequestContextProvider> contextProvider;
        private final ObjectProvider<RecordingResponseManager> responseManager;

        WebMvcConfiguration(ObjectProvider<ResponseStateChannel> channel,
                            ObjectProvider<RequestContextProvider> contextProvider,
                            ObjectProvider<RecordingResponseManager> responseManager) {
            this.channel = channel;
            this.contextProvider = contextProvider;
            this.responseManager = responseManager;
        }

        @Bean
        public PaymentController paymentController() {
            return new PaymentController(channel, contextProvider);
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new StubIdempotentCore(channel, responseManager));
        }

        @Override
        public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
            resolvers.add(0, new ViewRenderingExceptionResolver());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CoreConfiguration {

        @Bean
        public RecordingResponseManager responseManager() {
            return new RecordingResponseManager();
        }

        @Bean
        public OperationMetadataResolver operationMetadataResolver() {
            return new DefaultOperationMetadataResolver(
                    new DefaultOperationMetadataCache(),
                    new AnnotationDrivenOperationMetadataManager()
            );
        }

        @Bean
        public FingerprintMatcher fingerprintMatcher() {
            return new DefaultFingerprintMatcher(IdempotencyEventListener.NOOP);
        }

        @Bean
        public ObjectMapper objectMapper() {
            return Jackson2ObjectMapperBuilder.json().build();
        }

        @Bean
        public Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @RestController
    static class PaymentController {

        int payCalls;
        int refundCalls;
        int orderPayCalls;
        int rejectedCalls;
        int conflictingCalls;
        int declinedCalls;
        int expressionKeyedCalls;
        int keyedCalls;
        UUID lastIdempotencyKey;
        String lastPayBody;
        RequestContext lastRefundContext;

        private final ObjectProvider<ResponseStateChannel> channel;
        private final ObjectProvider<RequestContextProvider> contextProvider;

        PaymentController(ObjectProvider<ResponseStateChannel> channel,
                          ObjectProvider<RequestContextProvider> contextProvider) {
            this.channel = channel;
            this.contextProvider = contextProvider;
        }

        @Idempotent(headerName = HEADER_NAME, useFingerprint = Toggle.ENABLE)
        @PostMapping(value = "/payments", produces = MediaType.APPLICATION_JSON_VALUE)
        public ResponseEntity<String> pay(@RequestBody String body) {
            payCalls++;
            lastPayBody = body;
            return ResponseEntity.status(201).body("{\"paid\":10}");
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/orders/{id}/pay")
        public String payOrder(@PathVariable String id) {
            orderPayCalls++;
            return "paid:" + id;
        }

        @Idempotent(idempotencyKey = "#id")
        @PostMapping("/payments/{id}/by-expression")
        public String payByExpression(@PathVariable String id) {
            expressionKeyedCalls++;
            return "paid:" + id;
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/rejected")
        public ResponseEntity<String> rejected() {
            rejectedCalls++;
            return ResponseEntity.badRequest().body("rejected");
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/conflicting")
        public String conflicting() {
            conflictingCalls++;
            throw new OperationInProgressException("another request is already processing this key");
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/broken")
        public String broken() {
            throw new IllegalStateException("the business operation blew up");
        }

        /**
         * Stands for the aspect having committed the operation: the state is published the way the core
         * publishes it after the commit, and what fails afterwards reaches no exception resolver.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/failing-after-commit")
        public String failingAfterCommit() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            throw new IllegalStateException("failure after the operation was recorded");
        }

        /**
         * Same commit as above, and the failure is answered by {@link IdempifyControllerAdvice} - the other
         * branch in which an exception is resolved inside the chain.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/conflicting-after-commit")
        public String conflictingAfterCommit() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            throw new OperationInProgressException("another request is already processing this key");
        }

        /**
         * Same commit as above, and the failure is the rendering of a view. It comes after the exception
         * resolvers, so nothing but the completion mark sees it, and it leaves the servlet to be answered by
         * {@link FailureAnsweringFilter} standing between the response filter and the servlet.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping(SWALLOWED_AFTER_COMMIT_PATH)
        public ModelAndView swallowedAfterCommit() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            return new ModelAndView(new UnrenderableView());
        }

        /**
         * Same commit as above, and the failure is answered by a resolver that renders a view - the branch in
         * which Spring MVC exposes the servlet error attributes instead of its own exception attribute.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/failing-into-view")
        public String failingIntoView() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            throw new ViewAnsweredFailure();
        }

        /**
         * Same commit as above, but the failure is the rendering of the answer, and Spring MVC resolves it into
         * a 500 of its own inside the chain.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/unrenderable")
        public UnrenderableReceipt unrenderable() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            return new UnrenderableReceipt();
        }

        /**
         * Stands for the case the core answers from the repository: the operation was completed by an earlier
         * request whose response never reached the record, so what leaves the handler is a replay.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/replayed")
        public String replayed() {
            channel.getObject().publish(ResponseState.REPLAYED);
            return "replayed";
        }

        /**
         * Stands for a failure the core keeps on the record: the first call leaves it there, every later one that
         * gets this far is thrown it again.
         */
        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/declined")
        public String declined() {
            declinedCalls++;
            channel.getObject().publish(declinedCalls == 1 ? ResponseState.TRANSIENT : ResponseState.REPLAYED);
            throw new PaymentDeclinedException();
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/failing-with-error")
        public String failingWithError() {
            channel.getObject().publish(ResponseState.TRANSIENT);
            throw new AssertionError("the business operation failed with an error");
        }

        @ExceptionHandler(PaymentDeclinedException.class)
        public ResponseEntity<String> answerDeclined() {
            return ResponseEntity.status(402).body("declined");
        }

        @ExceptionHandler(AssertionError.class)
        public ResponseEntity<String> answerError() {
            return ResponseEntity.status(500).body("broken");
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/unkeyed")
        public String unkeyed() {
            throw new IdempotencyKeyException("HTTP header %s is null or empty".formatted(HEADER_NAME));
        }

        @Idempotent(headerName = HEADER_NAME)
        @PostMapping("/payments/keyed")
        public String keyed(@IdempotencyKey UUID idempotencyKey) {
            keyedCalls++;
            lastIdempotencyKey = idempotencyKey;
            return "paid";
        }

        @Idempotent(headerName = OWN_HEADER_NAME)
        @PostMapping("/payments/keyed-by-own-header")
        public String keyedByOwnHeader(@IdempotencyKey UUID idempotencyKey) {
            keyedCalls++;
            lastIdempotencyKey = idempotencyKey;
            return "paid";
        }

        @PostMapping("/refunds")
        public String refund() {
            refundCalls++;
            lastRefundContext = contextProvider.getObject().getContext();
            return "refunded";
        }
    }

    @RestController
    static class ExpressionKeyedController {

        @Idempotent(idempotencyKey = "#id")
        @PostMapping("/invoices/{id}")
        public String pay(@PathVariable String id, @IdempotencyKey UUID idempotencyKey) {
            return "paid:" + id;
        }
    }

    static class UnrenderableReceipt {

        public String getAmount() {
            throw new IllegalStateException("receipt cannot be rendered");
        }
    }

    static class PaymentDeclinedException extends RuntimeException {
        PaymentDeclinedException() {
            super("card declined");
        }
    }

    static class ViewAnsweredFailure extends RuntimeException {
        ViewAnsweredFailure() {
            super("failure after the operation was recorded");
        }
    }

    static class UnrenderableView implements View {

        @Override
        public void render(Map<String, ?> model, HttpServletRequest request, HttpServletResponse response) {
            throw new IllegalStateException("view cannot be rendered");
        }
    }

    /**
     * The common "exception handler filter": catches whatever leaves the servlet and writes an answer of its own,
     * so that nothing escapes to the response filter in front of it.
     */
    static class FailureAnsweringFilter extends OncePerRequestFilter {

        static final String BODY = "answered by a filter";

        @Override
        protected void doFilterInternal(@NonNull HttpServletRequest request,
                                        @NonNull HttpServletResponse response,
                                        @NonNull FilterChain filterChain) throws IOException {
            try {
                filterChain.doFilter(request, response);
            } catch (Exception e) {
                response.setStatus(500);
                response.getWriter().write(BODY);
            }
        }
    }

    /**
     * Answers {@link ViewAnsweredFailure} with a view to render rather than with a written body, the way
     * {@code SimpleMappingExceptionResolver} and view-based error pages do.
     */
    static class ViewRenderingExceptionResolver implements HandlerExceptionResolver {

        static final String ERROR = "rendered by a view";

        @Override
        public ModelAndView resolveException(HttpServletRequest request,
                                             HttpServletResponse response,
                                             Object handler,
                                             Exception ex) {
            if (!(ex instanceof ViewAnsweredFailure)) {
                return null;
            }
            ModelAndView modelAndView = new ModelAndView(new MappingJackson2JsonView(), Map.of("error", ERROR));
            modelAndView.setStatus(HttpStatus.SERVICE_UNAVAILABLE);
            return modelAndView;
        }
    }

    /**
     * Stands in for the core: turns what a call site declares into effective settings, the way an
     * {@code OperationMetadataManager} implementation would.
     */
    static class AnnotationDrivenOperationMetadataManager implements OperationMetadataManager {

        @Override
        public OperationMetadata merge(RawOperationMetadata metadata) {
            return merge(metadata, null);
        }

        @Override
        public OperationMetadata merge(RawOperationMetadata metadata, String configName) {
            return TestOperationMetadata.builder()
                    .headerName(headerNameOf(metadata))
                    .ttl(metadata.getTtl() == null ? OPERATION_TTL : metadata.getTtl())
                    .useFingerprint(metadata.getFingerprintToggle() == Toggle.ENABLE)
                    .fingerprintPolicy(new RawHashingFingerprintPolicy(new ThrowingEmptyBodyFallback()))
                    .build();
        }

        /**
         * A call site taking its key from an expression resolves to metadata without a header name, exactly as
         * the real manager leaves it - that is what keeps the filter from reading a key the operation is not
         * recorded under.
         */
        private String headerNameOf(RawOperationMetadata metadata) {
            if (!metadata.useHeaderName()) {
                return null;
            }
            return metadata.getHeaderName() == null ? HEADER_NAME : metadata.getHeaderName();
        }
    }

    /**
     * Stands in for the aspect and the operation manager of the core: it is their job to tell the module,
     * through the {@link ResponseStateChannel}, that the repository now holds a record of this operation.
     * Only what the filter reads back matters here, so the stand-in publishes on the same occasion the real
     * manager does - after the handler returned - and stays silent when it threw.
     */
    static class StubIdempotentCore implements HandlerInterceptor {

        private final ObjectProvider<ResponseStateChannel> channel;
        private final ObjectProvider<RecordingResponseManager> responseManager;

        StubIdempotentCore(ObjectProvider<ResponseStateChannel> channel,
                           ObjectProvider<RecordingResponseManager> responseManager) {
            this.channel = channel;
            this.responseManager = responseManager;
        }

        @Override
        public void postHandle(HttpServletRequest request,
                               HttpServletResponse response,
                               Object handler,
                               ModelAndView modelAndView) {
            if (!(handler instanceof HandlerMethod handlerMethod)
                    || !handlerMethod.hasMethodAnnotation(Idempotent.class)
                    || request.getHeader(HEADER_NAME) == null) {
                return;
            }
            claimWithFingerprint(request, handlerMethod);

            ResponseStateChannel responseStateChannel = channel.getObject();
            ResponseState alreadyPublished = responseStateChannel.consume();
            responseStateChannel.publish(alreadyPublished != null
                    ? alreadyPublished
                    : ResponseState.TRANSIENT);
        }

        private void claimWithFingerprint(HttpServletRequest request, HandlerMethod handlerMethod) {
            Idempotent annotation = handlerMethod.getMethodAnnotation(Idempotent.class);
            if (annotation == null || annotation.useFingerprint() != Toggle.ENABLE) {
                return;
            }

            UUID idempotencyKey;
            try {
                idempotencyKey = UUID.fromString(request.getHeader(HEADER_NAME));
            } catch (IllegalArgumentException iae) {
                return;
            }

            responseManager.getObject().recordClaimFingerprint(
                    idempotencyKey,
                    new RawHashingFingerprintPolicy(new ThrowingEmptyBodyFallback())
                            .generate(new HttpRequestContext(request))
            );
        }
    }

    /**
     * Stands in for the core manager: the filter is what this test exercises, so the row behind it is a map. Like
     * the real store it refuses an answer whose failure is not the outcome the row keeps.
     */
    static class RecordingResponseManager implements ResponseManager {

        final Map<UUID, Response> storage = new ConcurrentHashMap<>();
        private final Map<UUID, String> fingerprints = new ConcurrentHashMap<>();
        private final Map<UUID, String> keptFailures = new ConcurrentHashMap<>();

        /**
         * A real row carries the fingerprint the operation was claimed with, and the filter never supplies it -
         * the core writes it before the handler runs. The stand-in is told the same way.
         */
        void recordClaimFingerprint(UUID idempotencyKey, String fingerprint) {
            fingerprints.put(idempotencyKey, fingerprint);
        }

        /**
         * Puts the row into the state the core leaves it in when the operation failed and its failure is kept.
         */
        void keepFailure(UUID idempotencyKey, Class<? extends Throwable> failure) {
            keptFailures.put(idempotencyKey, failure.getName());
        }

        @Override
        public Optional<ResponseContainer> findByIdempotencyKey(UUID idempotencyKey) {
            Response stored = storage.get(idempotencyKey);
            return stored == null
                    ? Optional.empty()
                    : Optional.of(new DefaultResponseContainer(stored, fingerprints.get(idempotencyKey)));
        }

        @Override
        public void save(UUID idempotencyKey, String exceptionClassName, Response response) {
            requireSameOutcome(idempotencyKey, exceptionClassName);
            storage.put(idempotencyKey, response);
        }

        @Override
        public void saveIfAbsent(UUID idempotencyKey, String exceptionClassName, Response response) {
            requireSameOutcome(idempotencyKey, exceptionClassName);
            storage.putIfAbsent(idempotencyKey, response);
        }

        private void requireSameOutcome(UUID idempotencyKey, String exceptionClassName) {
            if (!Objects.equals(keptFailures.get(idempotencyKey), exceptionClassName)) {
                throw new OperationStatusMismatchException(
                        "Operation (idempotencyKey=%s) keeps another outcome".formatted(idempotencyKey)
                );
            }
        }
    }
}
