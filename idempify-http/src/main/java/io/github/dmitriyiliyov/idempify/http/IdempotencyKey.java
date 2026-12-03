package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.Idempotent;

import java.lang.annotation.*;
import java.util.UUID;

/**
 * Hands a controller method the idempotency key of the current request, read from the same header the operation
 * is recorded under.
 * <p>
 * The parameter has to be a {@link UUID}, and the method has to be {@link Idempotent} and take its key from a
 * header. Anything else is refused at startup.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@Documented
public @interface IdempotencyKey { }
