package io.github.dmitriyiliyov.idempify.core.request;

import io.github.dmitriyiliyov.idempify.core.IdempotencyKeyException;

/**
 * The incoming request, reduced to the four things idempotency needs: where the key is carried, and what the
 * fingerprint is computed over - path, method and body.
 * <p>
 * The names are HTTP's because HTTP is the only transport implemented so far; another transport maps its own
 * vocabulary onto them.
 */
public interface RequestContext {

    /**
     * Returns which transport this request arrived over, and with it which {@link KeyExtractor} reads its key.
     */
    RequestType getRequestType();

    /**
     * Returns the single value carried under this name, or {@code null} if the request carries none. A name
     * carried more than once is refused rather than resolved to one of its values: which one the client meant
     * cannot be told, and a guess would run the operation under a key the client may not have sent.
     *
     * @throws IdempotencyKeyException if the request carries more than one value under this name
     */
    String getHeader(String name);

    /**
     * Returns the request method, part of the fingerprint so that the same body sent to the same path by a
     * different verb is not treated as the same request.
     */
    String getMethod();

    /**
     * Returns the request path, part of the fingerprint so that one key reused against another endpoint is
     * not treated as a retry.
     */
    String getPath();

    /**
     * Returns the raw body, or {@code null} if the request has none - in which case the policy's
     * {@code EmptyBodyFallback} decides what is fingerprinted instead.
     */
    byte [] getBodyBytes();
}
