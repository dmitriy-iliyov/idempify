package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.conflict.ConflictHandlerResultException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

public class LoggingIdempotentProcessorDecorator extends AbstractIdempotentProcessorDecorator {

    private static final Logger log = LoggerFactory.getLogger(LoggingIdempotentProcessorDecorator.class);

    public LoggingIdempotentProcessorDecorator(IdempotentProcessor delegate) {
        super(delegate);
    }

    @Override
    public Object process(OperationContext context, OperationMetadata metadata) throws Throwable {
        try {
            return super.process(context, metadata);
        } catch (Throwable t) {
            logFailure(context.getIdempotencyKey(), t);
            throw t;
        }
    }

    /**
     * An {@link Error} and a broken conflict handler are told apart before the failure type is asked for: on an
     * interrupted thread that type is {@link FailureType#INTERRUPTED} whatever was thrown, and would hide them.
     */
    private void logFailure(UUID idempotencyKey, Throwable t) {
        if (t instanceof ConflictHandlerResultException || t instanceof Error) {
            log.error("Operation (idempotencyKey={}) failed with an unexpected error", idempotencyKey, t);
            return;
        }

        FailureType failureType = IdempotentProcessorUtils.libraryFailureTypeOf(t);
        if (failureType == null) {
            log.debug("Operation (idempotencyKey={}) was refused or ended exceptionally", idempotencyKey, t);
            return;
        }

        switch (failureType) {
            case FAILED_BEFORE_RUN ->
                    log.error("Operation (idempotencyKey={}) failed before its business method ran", idempotencyKey, t);
            case OUTCOME_NOT_RECORDED ->
                    log.error("Operation (idempotencyKey={}) ran, but its outcome was not recorded", idempotencyKey, t);
            case MISPLACED, INTERRUPTED ->
                    log.warn("Operation (idempotencyKey={}) failed for a reason of its call: {}", idempotencyKey, failureType, t);
        }
    }
}
