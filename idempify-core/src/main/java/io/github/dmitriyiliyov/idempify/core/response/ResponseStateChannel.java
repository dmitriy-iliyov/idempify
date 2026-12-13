package io.github.dmitriyiliyov.idempify.core.response;

import io.github.dmitriyiliyov.idempify.core.Idempotent;
import io.github.dmitriyiliyov.idempify.core.OperationMetadataResolver;

/**
 * Tells the code that answers the client where the response of the current call comes from, as the code that ran
 * or replayed the operation knows it. Scoped to one call: an implementation must never let one request see
 * another's state.
 * <p>
 * What is announced belongs to the operation of the current call, so a reader may attribute it to the
 * idempotency key it computed itself. That rests on where {@link Idempotent} sits - on an entry into the
 * system, so one call carries one operation and there is one state to announce - and on both entries taking
 * the key from the metadata of one {@link OperationMetadataResolver}, so they cannot arrive at two different
 * keys for the same request.
 */
public interface ResponseStateChannel {

    /**
     * Announces the state of the response this call is about to produce. Publishing again replaces
     * what was announced before.
     */
    void publish(ResponseState state);

    /**
     * Takes the announced state, or {@code null} if nothing was announced for this call - which is the normal
     * answer when the operation never reached the repository. Reading it consumes it.
     */
    ResponseState consume();
}
