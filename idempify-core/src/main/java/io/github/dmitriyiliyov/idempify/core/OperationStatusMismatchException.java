package io.github.dmitriyiliyov.idempify.core;

import java.util.UUID;

/**
 * Thrown when a conditional write finds no row in the state it required - the row is gone, someone else has
 * already moved it on, or it keeps another outcome than the one a response answers.
 * <p>
 * The last is ordinary: a request may still fail after its operation was recorded, and the answer to that
 * failure is refused this way. The others are not the outcome of two requests racing for one key: a duplicate
 * never reaches the write that completes an operation, it is answered from the record the winner left behind.
 * They mean the record was changed by something outside the flow - an external cleanup of expired rows, a manual
 * edit, or a duplicate that was let through and ran the business logic a second time.
 */
public class OperationStatusMismatchException extends IdempifyException {

    public OperationStatusMismatchException(String message) {
        super(message);
    }

    public OperationStatusMismatchException(UUID idempotencyKey, OperationStatus expectedStatus) {
        super("Operation (idempotencyKey=%s) was not in expected status %s".formatted(idempotencyKey, expectedStatus));
    }
}
