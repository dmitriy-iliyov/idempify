package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.response.ResponseState;

import java.util.Objects;
import java.util.UUID;

public class DefaultOperationDetail implements OperationDetail {

    private final UUID idempotencyKey;
    private final OperationStatus status;
    private final ResponseState responseState;
    private final Object result;

    public DefaultOperationDetail(UUID idempotencyKey,
                                  OperationStatus status,
                                  Object result,
                                  ResponseState responseState) {
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey cannot be null");
        this.status = Objects.requireNonNull(status, "status cannot be null");
        this.result = result;
        this.responseState = responseState;
    }

    @Override
    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    @Override
    public OperationStatus getStatus() {
        return status;
    }

    @Override
    public Object getResult() {
        return result;
    }

    @Override
    public ResponseState getResponseState() {
        return responseState;
    }

    @Override
    public String toString() {
        return "DefaultOperationDetail{" +
                "idempotencyKey=" + idempotencyKey +
                ", status=" + status +
                ", result=" + result +
                ", responseState=" + responseState +
                '}';
    }
}
