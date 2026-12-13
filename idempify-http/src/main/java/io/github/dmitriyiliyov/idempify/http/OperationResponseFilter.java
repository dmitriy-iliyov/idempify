package io.github.dmitriyiliyov.idempify.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dmitriyiliyov.idempify.core.IdempotencyKeyException;
import io.github.dmitriyiliyov.idempify.core.OperationMetadata;
import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMatcher;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMismatchException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintPolicy;
import io.github.dmitriyiliyov.idempify.core.request.KeyExtractor;
import io.github.dmitriyiliyov.idempify.core.response.*;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Answers a repeat from the response recorded on the operation, and records the response of a call that reached
 * the operation, provided it answers the outcome on the record: the original one over any other, that of a repeat
 * only onto a record that carries none.
 * <p>
 * An accelerator and not the guard against a second run: whether an operation has already run is settled by
 * the core on its own insert, so a lookup this filter could not complete lets the request through instead of
 * failing it.
 */
public class OperationResponseFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(OperationResponseFilter.class);
    private final IdempotentRequestMatcher matcher;
    private final ResponseStateChannel channel;
    private final FingerprintMatcher fingerprintMatcher;
    private final KeyExtractor keyExtractor;
    private final ResponseManager responseManager;
    private final ObjectMapper problemDetailMapper;
    private final Clock clock;

    /**
     * The mapper is not used as given: the filter serializes problems with a copy of it that carries
     * {@link ProblemDetailJacksonMixin}. Without that mixin the problem's own properties end up nested under
     * {@code properties}, while the advice - which writes through Spring's message converter - always answers
     * flat. The copy makes both shapes equal whatever mapper the application configured, and leaves the
     * caller's own mapper untouched.
     */
    public OperationResponseFilter(IdempotentRequestMatcher matcher,
                                   ResponseStateChannel channel,
                                   FingerprintMatcher fingerprintMatcher,
                                   KeyExtractor keyExtractor,
                                   ResponseManager responseManager,
                                   ObjectMapper mapper,
                                   Clock clock) {
        this.matcher = Objects.requireNonNull(matcher, "matcher cannot be null");
        this.channel = Objects.requireNonNull(channel, "channel cannot be null");
        this.fingerprintMatcher = Objects.requireNonNull(fingerprintMatcher, "fingerprintMatcher cannot be null");
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor cannot be null");
        this.responseManager = Objects.requireNonNull(responseManager, "responseManager cannot be null");
        this.problemDetailMapper = Objects.requireNonNull(mapper, "mapper cannot be null")
                .copy()
                .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        this.clock = Objects.requireNonNull(clock, "clock cannot be null");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        OperationMetadata metadata = matcher.match(request);
        if (metadata == null) {
            filterChain.doFilter(request, response);
            return;
        }

        HttpServletRequest wrappedRequest = wrapRequest(metadata, request);

        UUID idempotencyKey = extractIdempotencyKey(metadata, wrappedRequest);
        if (idempotencyKey == null) {
            filterChain.doFilter(wrappedRequest, response);
            return;
        }

        String fingerprint = generateFingerprint(idempotencyKey, metadata, wrappedRequest, response);
        if (metadata.useFingerprint() && fingerprint != null && fingerprint.isBlank()) {
            return;
        }

        boolean shouldReturn = replayRecorded(idempotencyKey, metadata, fingerprint, request, response);
        if (shouldReturn) {
            return;
        }

        ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(wrappedRequest, wrappedResponse);
            recordResponse(idempotencyKey, metadata, wrappedRequest, wrappedResponse);
        } finally {
            wrappedResponse.copyBodyToResponse();
        }
    }

    private HttpServletRequest wrapRequest(OperationMetadata metadata, HttpServletRequest request) {
        return metadata.useFingerprint()
                ? new ContentCachingRequestWrapper(request)
                : request;
    }

    private UUID extractIdempotencyKey(OperationMetadata metadata, HttpServletRequest request) {
        if (!metadata.useHeaderName()) {
            log.info("Idempotency key of {} comes from an expression, so the recorded response cannot be reached here", request.getRequestURI());
            return null;
        }

        String headerName = metadata.getHeaderName();

        try {
            return keyExtractor.extract(headerName, new HttpRequestContext(request));
        } catch (IdempotencyKeyException e) {
            log.debug("Cannot extract idempotency key from header {}, leaving it to the aspect: {}", headerName, e.getMessage());
            return null;
        }
    }

    private String generateFingerprint(UUID idempotencyKey, OperationMetadata metadata,
                                       HttpServletRequest request, HttpServletResponse response) {
        if (metadata.useFingerprint()) {
            String fingerprint;
            try {
                FingerprintPolicy policy = metadata.getFingerprintPolicy();
                fingerprint = policy.generate(new HttpRequestContext(request));
            } catch (Exception e) {
                log.error("Error when generating fingerprint", e);
                FingerprintExceptionFilterUtils.ofExceptionallyGenerate(
                        request,
                        response,
                        idempotencyKey,
                        problemDetailMapper,
                        clock.instant()
                );
                return "";
            }

            if (fingerprint == null || fingerprint.isBlank()) {
                FingerprintExceptionFilterUtils.ofInvalid(
                        request,
                        response,
                        idempotencyKey,
                        problemDetailMapper,
                        clock.instant()
                );
                return "";
            }

            return fingerprint;
        }
        return null;
    }

    private boolean replayRecorded(UUID idempotencyKey,
                                   OperationMetadata metadata,
                                   String fingerprint,
                                   HttpServletRequest request,
                                   HttpServletResponse response) throws IOException {
        Optional<ResponseContainer> nullableResponseContainer = findResponse(idempotencyKey);
        if (nullableResponseContainer.isEmpty()) {
            return false;
        }
        ResponseContainer responseContainer = nullableResponseContainer.get();

        if (metadata.useFingerprint()) {
            try {
                fingerprintMatcher.match(
                        fingerprint,
                        responseContainer.getFingerprint(),
                        metadata.getFingerprintPolicy(),
                        idempotencyKey
                );
            } catch (FingerprintMismatchException fme) {
                log.warn("Operation (idempotencyKey={}) fingerprint does not match the recorded response", idempotencyKey);
                FingerprintExceptionFilterUtils.ofMismatch(
                        request,
                        response,
                        idempotencyKey,
                        problemDetailMapper,
                        clock.instant()
                );
                return true;
            } catch (Exception e) {
                log.error("Operation (idempotencyKey={}) fingerprint matching failed when checking the recorded response", idempotencyKey, e);
                FingerprintExceptionFilterUtils.ofExceptionallyMatch(
                        request,
                        response,
                        idempotencyKey,
                        problemDetailMapper,
                        clock.instant()
                );
                return true;
            }
        }
        FilterUtils.writeToServletResponse(idempotencyKey, response, responseContainer.getResponse());
        return true;
    }

    private Optional<ResponseContainer> findResponse(UUID idempotencyKey) {
        try {
            return responseManager.findByIdempotencyKey(idempotencyKey);
        } catch (Exception e) {
            log.error("Error when looking up the recorded operation response (idempotencyKey={})", idempotencyKey, e);
            return Optional.empty();
        }
    }

    private void recordResponse(UUID idempotencyKey,
                                OperationMetadata metadata,
                                HttpServletRequest request,
                                ContentCachingResponseWrapper responseWrapper) {
        try {
            if (!FilterUtils.wasDispatchCompleted(request)) {
                log.debug(
                        "Operation (idempotencyKey={}) response is not recorded: the request failed after it was recorded",
                        idempotencyKey
                );
                return;
            }

            ResponseState responseState;
            try {
                responseState = channel.consume();
            } catch (Exception e) {
                log.error("Error when consuming operation (idempotencyKey={}) response state", idempotencyKey, e);
                return;
            }

            if (responseState != null && ResponseState.FOR_RECORDING.contains(responseState)) {
                String exceptionClassName = DispatchFailureMarkingResolver.getAndClearAttribute(request);
                Response operationResponse = new HttpResponseProvider(metadata.getResponseConfig()).provide(responseWrapper);
                saveResponse(idempotencyKey, responseState, exceptionClassName, operationResponse);
                return;
            }

            log.debug("Operation (idempotencyKey={}) response is not recorded: its state is {}",
                    idempotencyKey, responseState);
        } catch (Exception e) {
            log.error("Error when saving operation (idempotencyKey={}) response", idempotencyKey, e);
        }
    }

    /**
     * A refusal of an answer to a failure is expected: the failure came after the operation, so it is not the
     * outcome on the record. The refusal of an answer no failure stands behind is let out.
     */
    private void saveResponse(UUID idempotencyKey,
                              ResponseState responseState,
                              String exceptionClassName,
                              Response response) {
        try {
            if (ResponseState.TRANSIENT.equals(responseState)) {
                responseManager.save(idempotencyKey, exceptionClassName, response);
            } else {
                responseManager.saveIfAbsent(idempotencyKey, exceptionClassName, response);
            }
        } catch (OperationStatusMismatchException osme) {
            if (exceptionClassName == null) {
                throw osme;
            }
            log.debug("Operation (idempotencyKey={}) response is not recorded: it answers {}, which is not the recorded outcome",
                    idempotencyKey, exceptionClassName);
        }
    }
}
