package io.github.dmitriyiliyov.idempify.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dmitriyiliyov.idempify.core.OperationMetadata;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMatcher;
import io.github.dmitriyiliyov.idempify.core.fingerprint.RawHashingFingerprintPolicy;
import io.github.dmitriyiliyov.idempify.core.fingerprint.ThrowingEmptyBodyFallback;
import io.github.dmitriyiliyov.idempify.core.response.ResponseManager;
import io.github.dmitriyiliyov.idempify.core.response.ResponseStateChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Form requests against a real container. It parses form parameters out of the stream the filter has already
 * drained for the fingerprint, which {@code MockMvc} cannot show: it is given the parameters ready-made.
 */
class IdempifyHttpFormComponentTest {

    private AnnotationConfigServletWebServerApplicationContext context;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigServletWebServerApplicationContext(ServerConfiguration.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    @DisplayName("CT request when a fingerprinted endpoint takes form parameters should pass them to the handler")
    void request_whenFingerprintedEndpointTakesFormParameters_shouldPassThemToHandler() throws Exception {
        // when
        HttpResponse<String> response = post("/params?page=1", "amount=10&note=a+b");

        // then
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("10|a b|1");
    }

    @Test
    @DisplayName("CT request when a fingerprinted endpoint binds a form to an object should fill its fields")
    void request_whenFingerprintedEndpointBindsFormToObject_shouldFillItsFields() throws Exception {
        // when
        HttpResponse<String> response = post("/model", "amount=10&note=a+b");

        // then
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("10|a b");
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:%d%s".formatted(context.getWebServer().getPort(), path)))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class ServerConfiguration {

        @Bean
        public TomcatServletWebServerFactory webServerFactory() {
            return new TomcatServletWebServerFactory(0);
        }

        @Bean
        public DispatcherServlet dispatcherServlet() {
            return new DispatcherServlet();
        }

        @Bean
        public PaymentController paymentController() {
            return new PaymentController();
        }

        @Bean
        public FilterRegistrationBean<OperationResponseFilter> operationResponseFilter() {
            OperationMetadata metadata = TestOperationMetadata.builder()
                    .useFingerprint(true)
                    .fingerprintPolicy(new RawHashingFingerprintPolicy(new ThrowingEmptyBodyFallback()))
                    .build();
            IdempotentRequestMatcher matcher = mock(IdempotentRequestMatcher.class);
            when(matcher.match(any())).thenReturn(metadata);
            return new FilterRegistrationBean<>(new OperationResponseFilter(
                    matcher,
                    mock(ResponseStateChannel.class),
                    mock(FingerprintMatcher.class),
                    new HttpKeyExtractor(),
                    mock(ResponseManager.class),
                    new ObjectMapper(),
                    Clock.systemUTC()
            ));
        }
    }

    @RestController
    static class PaymentController {

        @PostMapping("/params")
        public String params(@RequestParam("amount") String amount,
                             @RequestParam("note") String note,
                             @RequestParam("page") String page) {
            return "%s|%s|%s".formatted(amount, note, page);
        }

        @PostMapping("/model")
        public String model(@ModelAttribute Payment payment) {
            return "%s|%s".formatted(payment.amount(), payment.note());
        }
    }

    record Payment(String amount, String note) {}
}
