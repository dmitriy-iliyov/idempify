package io.github.dmitriyiliyov.idempify.core.response;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public abstract class AbstractResponseRepositoryDecorator implements ResponseRepository {

    private final ResponseRepository delegate;

    public AbstractResponseRepositoryDecorator(ResponseRepository delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate cannot be null");
    }

    @Override
    public RawResponseContainer save(UUID idempotencyKey, String exceptionClassName, String response,
                                     Set<OperationStatus> onStatuses) {
        return delegate.save(idempotencyKey, exceptionClassName, response, onStatuses);
    }

    @Override
    public RawResponseContainer saveIfAbsent(UUID idempotencyKey, String exceptionClassName, String response,
                                             Set<OperationStatus> onStatuses) {
        return delegate.saveIfAbsent(idempotencyKey, exceptionClassName, response, onStatuses);
    }

    @Override
    public Optional<RawResponseContainer> findByIdempotencyKey(UUID idempotencyKey) {
        return delegate.findByIdempotencyKey(idempotencyKey);
    }
}
