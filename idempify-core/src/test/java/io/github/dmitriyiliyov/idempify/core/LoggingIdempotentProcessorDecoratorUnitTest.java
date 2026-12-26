package io.github.dmitriyiliyov.idempify.core;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import io.github.dmitriyiliyov.idempify.core.conflict.ConflictHandlerResultException;
import io.github.dmitriyiliyov.idempify.core.conflict.OperationInProgressException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMismatchException;
import io.github.dmitriyiliyov.idempify.core.result.ResultType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * The one place a failed call is logged: only a failure of the library or of the JVM is an {@code ERROR}, a call
 * that is misplaced or interrupted is a {@code WARN}, and what the library answers by design - a refusal or the
 * operation's own failure - stays at {@code DEBUG}. The caller receives that very exception every time.
 */
@ExtendWith(MockitoExtension.class)
class LoggingIdempotentProcessorDecoratorUnitTest {

    private static final UUID KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    @Mock
    private IdempotentProcessor delegate;

    private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingIdempotentProcessorDecorator.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    @BeforeEach
    void setUp() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        Thread.interrupted();
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    @DisplayName("UT constructor when delegate is null should throw NullPointerException")
    void constructor_whenDelegateIsNull_shouldThrowNullPointerException() {
        assertThatThrownBy(() -> new LoggingIdempotentProcessorDecorator(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("delegate cannot be null");
    }

    @Test
    @DisplayName("UT process() when the call is answered should hand back the answer and log nothing")
    void process_whenCallIsAnswered_shouldHandBackAnswerAndLogNothing() throws Throwable {
        // given
        OperationContext context = context();
        OperationMetadata metadata = metadata();
        when(delegate.process(context, metadata)).thenReturn("charged");

        // when
        Object result = tested().process(context, metadata);

        // then
        assertThat(result).isEqualTo("charged");
        assertThat(appender.list).isEmpty();
    }

    @Test
    @DisplayName("UT process() when the call failed before the operation ran should log an error")
    void process_whenCallFailedBeforeOperationRan_shouldLogError() throws Throwable {
        // given
        EarlyFailureException failure = new EarlyFailureException(KEY, new IllegalStateException("store down"));
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the claim could not be taken should log an error")
    void process_whenClaimCouldNotBeTaken_shouldLogError() throws Throwable {
        // given
        OperationLockFailedException failure =
                new OperationLockFailedException(KEY, new IllegalStateException("store down"));
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the result of the operation was not recorded should log an error")
    void process_whenResultOfOperationWasNotRecorded_shouldLogError() throws Throwable {
        // given
        ResultNotRecordedException failure = new ResultNotRecordedException(KEY, new IllegalStateException("store down"));
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the failed operation could be neither released nor kept should log an error")
    void process_whenFailedOperationCouldBeNeitherReleasedNorKept_shouldLogError() throws Throwable {
        // given
        FailureNotRecordedException failure = new FailureNotRecordedException(
                KEY, new IllegalStateException("store down"), new IllegalArgumentException("card declined"));
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the outcome was not recorded on an interrupted thread should still log an error")
    void process_whenOutcomeWasNotRecordedOnInterruptedThread_shouldStillLogError() throws Throwable {
        // given
        ResultNotRecordedException failure = new ResultNotRecordedException(KEY, new IllegalStateException("store down"));
        givenDelegateThrowsOnInterruptedThread(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the call was made inside a transaction it does not own should log a warning")
    void process_whenCallWasMadeInsideTransactionItDoesNotOwn_shouldLogWarning() throws Throwable {
        // given
        ForeignTransactionException failure = new ForeignTransactionException("must own its transaction");
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.WARN, failure);
    }

    @Test
    @DisplayName("UT process() when a nested call was refused should log a warning")
    void process_whenNestedCallWasRefused_shouldLogWarning() throws Throwable {
        // given
        NestedIdempotencyException failure = new NestedIdempotencyException();
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.WARN, failure);
    }

    @Test
    @DisplayName("UT process() when the operation was interrupted should log a warning")
    void process_whenOperationWasInterrupted_shouldLogWarning() throws Throwable {
        // given
        InterruptedException failure = new InterruptedException("shutting down");
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.WARN, failure);
    }

    @Test
    @DisplayName("UT process() when the operation failed on an interrupted thread should log a warning and leave the flag set")
    void process_whenOperationFailedOnInterruptedThread_shouldLogWarningAndLeaveFlagSet() throws Throwable {
        // given
        IllegalStateException failure = new IllegalStateException("gateway call aborted");
        givenDelegateThrowsOnInterruptedThread(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertLoggedOnceAt(Level.WARN, failure);
    }

    @Test
    @DisplayName("UT process() when the conflict handler answered with something unusable should log an error")
    void process_whenConflictHandlerAnsweredWithSomethingUnusable_shouldLogError() throws Throwable {
        // given
        ConflictHandlerResultException failure = new ConflictHandlerResultException("handler returned null");
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the delegate throws an error should log an error")
    void process_whenDelegateThrowsError_shouldLogError() throws Throwable {
        // given
        OutOfMemoryError error = new OutOfMemoryError("heap exhausted");
        givenDelegateThrows(error);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(error);
        assertLoggedOnceAt(Level.ERROR, error);
    }

    @Test
    @DisplayName("UT process() when the delegate throws an error on an interrupted thread should still log an error")
    void process_whenDelegateThrowsErrorOnInterruptedThread_shouldStillLogError() throws Throwable {
        // given
        OutOfMemoryError error = new OutOfMemoryError("heap exhausted");
        givenDelegateThrowsOnInterruptedThread(error);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(error);
        assertLoggedOnceAt(Level.ERROR, error);
    }

    @Test
    @DisplayName("UT process() when the conflict handler is broken on an interrupted thread should still log an error")
    void process_whenConflictHandlerIsBrokenOnInterruptedThread_shouldStillLogError() throws Throwable {
        // given
        ConflictHandlerResultException failure = new ConflictHandlerResultException("handler returned null");
        givenDelegateThrowsOnInterruptedThread(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.ERROR, failure);
    }

    @Test
    @DisplayName("UT process() when the call was refused for a conflict should log at debug only")
    void process_whenCallWasRefusedForConflict_shouldLogAtDebugOnly() throws Throwable {
        // given
        OperationInProgressException refusal = new OperationInProgressException("already in progress");
        givenDelegateThrows(refusal);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(refusal);
        assertLoggedOnceAt(Level.DEBUG, refusal);
    }

    @Test
    @DisplayName("UT process() when the call was refused for its fingerprint should log at debug only")
    void process_whenCallWasRefusedForItsFingerprint_shouldLogAtDebugOnly() throws Throwable {
        // given
        FingerprintMismatchException refusal = new FingerprintMismatchException(null, "mismatch");
        givenDelegateThrows(refusal);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(refusal);
        assertLoggedOnceAt(Level.DEBUG, refusal);
    }

    @Test
    @DisplayName("UT process() when the operation itself failed should log at debug only")
    void process_whenOperationItselfFailed_shouldLogAtDebugOnly() throws Throwable {
        // given
        IllegalStateException failure = new IllegalStateException("card declined");
        givenDelegateThrows(failure);

        // when / then
        assertThatThrownBy(() -> tested().process(context(), metadata())).isSameAs(failure);
        assertLoggedOnceAt(Level.DEBUG, failure);
    }

    private LoggingIdempotentProcessorDecorator tested() {
        return new LoggingIdempotentProcessorDecorator(delegate);
    }

    private void givenDelegateThrows(Throwable thrown) throws Throwable {
        when(delegate.process(any(), any())).thenThrow(thrown);
    }

    private void givenDelegateThrowsOnInterruptedThread(Throwable thrown) throws Throwable {
        when(delegate.process(any(), any())).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw thrown;
        });
    }

    private void assertLoggedOnceAt(Level level, Throwable thrown) {
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(level);
            assertThat(event.getFormattedMessage()).contains(KEY.toString());
            assertThat(((ThrowableProxy) event.getThrowableProxy()).getThrowable()).isSameAs(thrown);
        });
    }

    private static OperationContext context() {
        return new DefaultOperationContext(ResultType.ofClass(String.class), () -> "charged", KEY, null);
    }

    private static OperationMetadata metadata() {
        return TestOperationMetadata.builder().build();
    }
}
