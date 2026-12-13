package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.response.ResponseState;
import io.github.dmitriyiliyov.idempify.core.response.ResponseStateChannel;

/**
 * Runs {@link ProcessorType#EXTERNAL_NON_BLOCKING}: the business method runs outside any transaction of the
 * library, so its effect stays whatever happens to the record, and the outcome is written after it returns -
 * the result onto the record, or a failure released or kept on it.
 * <p>
 * An outcome that could not be written keeps the claim: the call fails with {@link ResultNotRecordedException},
 * and the key stays held until the lease runs out instead of being freed for a repeat that would run the
 * operation again at once.
 * <p>
 * A call already inside a transaction is refused before anything is claimed.
 */
public class ExternalNonBlockingIdempotentProcessor extends AbstractNonBlockingIdempotentProcessor {

    public ExternalNonBlockingIdempotentProcessor(NonBlockingOperationManager manager,
                                                  ResponseStateChannel stateChannel,
                                                  IdempotencyEventListener eventListener) {
        super(manager, stateChannel, eventListener);
    }

    @Override
    public Object process(OperationContext context, OperationMetadata metadata) throws Throwable {
        isTransactionExists();

        NonBlockingOperationDetail detail = null;
        ResponseState responseState = ResponseState.TRANSIENT;
        boolean shouldUnlock = true;
        boolean wasOperationExceptionally = false;

        LockDetail lockDetail = tryLock(context, metadata);
        IdempotentProcessorUtils.CallProgress progress = new IdempotentProcessorUtils.CallProgress();
        try {
            detail = fetchAndValidate(context, metadata, lockDetail);

            if (OperationStatus.IN_PROCESS.equals(detail.getStatus())) {
                Object result;
                progress.markOperationStarted();
                try {
                    result = context.getCallback().call();
                } catch (Throwable t) {
                    wasOperationExceptionally = true;
                    try {
                        responseState = guardBusinessFailure(
                                t, context, metadata, lockDetail.getLockToken(), progress
                        );
                    } catch (Throwable th) {
                        responseState = ResponseState.ABSENT_DUE_TO_EXCEPTION;
                        shouldUnlock = false;
                        throw th;
                    }
                    throw t;
                }

                try {
                    detail = manager.complete(detail, result, metadata.getTtl());
                    eventListener.onSuccess();
                } catch (Throwable t) {
                    responseState = ResponseState.ABSENT_DUE_TO_EXCEPTION;
                    shouldUnlock = false;
                    if (t instanceof Exception e) {
                        throw new ResultNotRecordedException(context.getIdempotencyKey(), e);
                    }
                    throw t;
                }
            } else {
                eventListener.onDuplicate();
                if (OperationStatus.EXCEPTIONALLY_PROCESSED.equals(detail.getStatus())) {
                    throw (Throwable) detail.getResult();
                }
            }

            return detail.getResult();
        } catch (Throwable t) {
            if (wasOperationExceptionally || t instanceof IdempifyException || t instanceof Error || isReplayedFailure(detail, t)) {
                throw t;
            }
            throw progress.isOperationStarted()
                    ? new ResultNotRecordedException(context.getIdempotencyKey(), t)
                    : new EarlyFailureException(context.getIdempotencyKey(), t);
        } finally {
            publishState(detail, responseState);
            if (lockDetail.isAcquired() && shouldUnlock) {
                unlock(context, lockDetail, progress);
            }
        }
    }

    @Override
    public ProcessorType getType() {
        return ProcessorType.EXTERNAL_NON_BLOCKING;
    }
}
