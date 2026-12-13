package io.github.dmitriyiliyov.idempify.core.response;

import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;

import java.util.Optional;
import java.util.UUID;

/**
 * Puts the response of a completed operation onto its record and reads it back for a replay, keeping the
 * serialization the record needs away from the transport that produces and consumes the response.
 * <p>
 * An empty lookup covers a key nothing was ever claimed under, a record that carries no response yet and a
 * response past its expiry - a caller that has to tell those apart cannot do it here.
 * <p>
 * Both writes take the class name of the failure the response answers, {@code null} when it answers a result, and
 * throw {@link OperationStatusMismatchException} when that is not the outcome the record keeps.
 */
public interface ResponseManager {

    /**
     * Records the response of the call that ran the operation, replacing one a repeat may have recorded first.
     */
    void save(UUID idempotencyKey, String exceptionClassName, Response response);

    /**
     * Records the response of a repeat, rebuilt from the stored outcome, only where the record carries none.
     */
    void saveIfAbsent(UUID idempotencyKey, String exceptionClassName, Response response);

    Optional<ResponseContainer> findByIdempotencyKey(UUID idempotencyKey);
}
