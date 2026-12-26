package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.response.ResponseState;

import java.util.UUID;

public class DefaultNonBlockingOperationDetail extends DefaultOperationDetail implements NonBlockingOperationDetail {

    private final boolean isAcquired;
    private final UUID lockToken;

    public DefaultNonBlockingOperationDetail(boolean isAcquired,
                                             UUID lockToken,
                                             UUID idempotencyKey,
                                             OperationStatus status,
                                             Object result,
                                             ResponseState responseState) {
        super(idempotencyKey, status, result, responseState);
        this.isAcquired = isAcquired;
        this.lockToken = lockToken;
    }

    public DefaultNonBlockingOperationDetail(LockDetail lockDetail,
                                             NonBlockingOperation operation,
                                             ResponseState responseState) {
        this(lockDetail.isAcquired(),
                lockDetail.getLockToken(),
                operation.getIdempotencyKey(),
                operation.getStatus(),
                operation.getResult(),
                responseState);
    }

    @Override
    public boolean isAcquired() {
        return isAcquired;
    }

    @Override
    public UUID getLockToken() {
        return lockToken;
    }
}
