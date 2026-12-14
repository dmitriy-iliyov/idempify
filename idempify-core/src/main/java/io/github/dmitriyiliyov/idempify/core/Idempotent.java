package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.conflict.ConflictHandleStrategyToggle;

import java.lang.annotation.*;
import java.util.concurrent.TimeUnit;

/**
 * Marks a method as idempotent, ensuring that it is executed only once for a given idempotency key.
 * <p>
 * This annotation triggers an aspect that intercepts the method call, checks for a unique idempotency key,
 * and stores the result. Subsequent calls with the same key will return the stored result without
 * re-executing the method, until the TTL expires. Only {@code public} methods are matched, and only when
 * reached through the Spring proxy - a call from inside the same bean bypasses the aspect entirely.
 * <p>
 * Every attribute here is optional, and each setting has a value meaning "not specified at this call site": an
 * empty string, a negative {@link #ttl()} or {@link #lockTtl()}, an empty {@link #recordFor()},
 * {@link ConflictHandleStrategyToggle#UNSELECTED}, {@link ProcessorTypeToggle#UNSELECTED} and
 * {@link Toggle#UNSELECTED}; {@link #timeUnit()} only qualifies the two durations. What a call site leaves
 * unspecified is decided by the config it names in {@link #config()}, and failing that by the global
 * properties.
 *
 * @see Toggle
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Documented
public @interface Idempotent {

    String config() default "";

    String idempotencyKey() default "";

    String headerName() default "";

    long ttl() default -1;

    long lockTtl() default -1;

    TimeUnit timeUnit() default TimeUnit.HOURS;

    ProcessorTypeToggle processorType() default ProcessorTypeToggle.UNSELECTED;

    ConflictHandleStrategyToggle onConflict() default ConflictHandleStrategyToggle.UNSELECTED;

    Toggle useFingerprint() default Toggle.UNSELECTED;

    Toggle useRecordFor() default Toggle.UNSELECTED;

    /**
     * Failures of the business method, subclasses included, that are kept on the record and thrown to every repeat
     * until the record expires; any other failure releases the key.
     * <p>
     * A failure is recorded after the business method has failed and, under
     * {@link ProcessorType#TRANSACTIONAL_NON_BLOCKING}, after its transaction has rolled back. If that write does
     * not happen - the process died, the store was unreachable, the lease ran out - the failure is lost, and a
     * repeat may run the operation again with a different outcome. The caller of the failed attempt is not given the
     * failure as an answer in that case. Under the transactional processor a refusal returned as a value has no
     * such gap: it commits together with whatever the business method wrote.
     */
    Class<? extends Throwable> [] recordFor() default {};
}
