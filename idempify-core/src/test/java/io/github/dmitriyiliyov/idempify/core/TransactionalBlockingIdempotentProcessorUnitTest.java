package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.config.IdempifyDefaults;
import io.github.dmitriyiliyov.idempify.core.conflict.OperationInProgressException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMismatchException;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintPolicy;
import io.github.dmitriyiliyov.idempify.core.response.ResponseState;
import io.github.dmitriyiliyov.idempify.core.response.ResponseStateChannel;
import io.github.dmitriyiliyov.idempify.core.result.ResultType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransactionalBlockingIdempotentProcessorUnitTest {

    private static final UUID KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final Duration TTL = Duration.parse(IdempifyDefaults.TTL_VALUE);
    private static final ResultType RESULT_TYPE = ResultType.ofClass(String.class);

    @Mock
    TransactionTemplate transactionTemplate;

    @Mock
    BlockingOperationManager operationManager;

    @Mock
    ResponseStateChannel channel;

    @Mock
    IdempotencyEventListener eventListener;

    @InjectMocks
    TransactionalBlockingIdempotentProcessor tested;

    @AfterEach
    void tearDown() {
        Thread.interrupted();
    }

    @Test
    @DisplayName("UT constructor when transactionTemplate is null should throw NullPointerException")
    void constructor_whenTransactionTemplateIsNull_shouldThrowNullPointerException() {
        assertThatThrownBy(() -> new TransactionalBlockingIdempotentProcessor(null, operationManager, channel, eventListener))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("transactionTemplate cannot be null");
    }

    @ParameterizedTest
    @EnumSource(value = Propagation.class, names = {"SUPPORTS", "NOT_SUPPORTED", "NEVER", "MANDATORY"})
    @DisplayName("UT constructor when the template cannot open a transaction of its own should throw IllegalArgumentException")
    void constructor_whenTemplateCannotOpenTransactionOfItsOwn_shouldThrowIllegalArgumentException(Propagation propagation) {
        assertThatThrownBy(() -> new TransactionalBlockingIdempotentProcessor(
                template(propagation), operationManager, channel, eventListener))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must open a transaction of its own");
    }

    @ParameterizedTest
    @EnumSource(value = Propagation.class, names = {"REQUIRED", "REQUIRES_NEW", "NESTED"})
    @DisplayName("UT constructor when the template opens a transaction of its own should be built")
    void constructor_whenTemplateOpensTransactionOfItsOwn_shouldBeBuilt(Propagation propagation) {
        assertThatCode(() -> new TransactionalBlockingIdempotentProcessor(
                template(propagation), operationManager, channel, eventListener))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT constructor when operationManager is null should throw NullPointerException")
    void constructor_whenOperationManagerIsNull_shouldThrowNullPointerException() {
        assertThatThrownBy(() -> new TransactionalBlockingIdempotentProcessor(transactionTemplate, null, channel, eventListener))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("operationManager cannot be null");
    }

    @Test
    @DisplayName("UT constructor when stateChannel is null should throw NullPointerException")
    void constructor_whenStateChannelIsNull_shouldThrowNullPointerException() {
        assertThatThrownBy(() -> new TransactionalBlockingIdempotentProcessor(transactionTemplate, operationManager, null, eventListener))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("stateChannel cannot be null");
    }

    @Test
    @DisplayName("UT constructor when eventListener is null should throw NullPointerException")
    void constructor_whenEventListenerIsNull_shouldThrowNullPointerException() {
        assertThatThrownBy(() -> new TransactionalBlockingIdempotentProcessor(transactionTemplate, operationManager, channel, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("eventListener cannot be null");
    }

    @Test
    @DisplayName("UT getType() should return BLOCKING")
    void getType_shouldReturnBlocking() {
        assertThat(tested.getType()).isEqualTo(ProcessorType.TRANSACTIONAL_BLOCKING);
    }

    @Test
    @DisplayName("UT process() when the operation is already processed should return the stored result without running the operation")
    void process_whenOperationIsAlreadyProcessed_shouldReturnStoredResultWithoutRunningOperation() throws Throwable {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.REPLAYED, "replayed"));

        // when
        Object result = tested.process(context, metadata);

        // then
        assertThat(result).isEqualTo("replayed");
        assertThat(callback.calls).isZero();
        verify(operationManager, never()).complete(any(), any(), any());
    }

    @Test
    @DisplayName("UT process() when the operation was only claimed should run it and complete it")
    void process_whenOperationWasOnlyClaimed_shouldRunItAndCompleteIt() throws Throwable {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh"));

        // when
        Object result = tested.process(context, metadata);

        // then
        assertThat(result).isEqualTo("fresh");
        assertThat(callback.calls).isEqualTo(1);
        verify(operationManager, times(1)).complete(KEY, "fresh", TTL);
    }

    @Test
    @DisplayName("UT process() when the operation ran should count a success and not a duplicate")
    void process_whenOperationRan_shouldCountSuccessAndNotDuplicate() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh"));

        // when
        tested.process(context, metadata);

        // then
        verify(eventListener, times(1)).onSuccess();
        verify(eventListener, never()).onDuplicate();
    }

    @Test
    @DisplayName("UT process() when the operation is replayed should count a duplicate and not a success")
    void process_whenOperationIsReplayed_shouldCountDuplicateAndNotSuccess() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.REPLAYED, "replayed"));

        // when
        tested.process(context, metadata);

        // then
        verify(eventListener, times(1)).onDuplicate();
        verify(eventListener, never()).onSuccess();
    }

    @Test
    @DisplayName("UT process() when the operation returned null should replay that null without running it again")
    void process_whenOperationReturnedNull_shouldReplayThatNullWithoutRunningItAgain() throws Throwable {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.REPLAYED, null));

        // when
        Object result = tested.process(context, metadata);

        // then
        assertThat(result).isNull();
        assertThat(callback.calls).isZero();
    }

    @Test
    @DisplayName("UT process() when the transaction is through should publish what it recorded about the operation")
    void process_whenTransactionIsThrough_shouldPublishWhatItRecordedAboutOperation() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationDetail completed = detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL)).thenReturn(completed);

        // when
        tested.process(context, metadata);

        // then
        verify(channel, times(1)).publish(ResponseState.TRANSIENT);
    }

    @Test
    @DisplayName("UT process() when the operation is replayed should publish the replayed state too")
    void process_whenOperationIsReplayed_shouldPublishReplayedStateToo() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationDetail replayed = detail(OperationStatus.PROCESSED, ResponseState.REPLAYED, "replayed");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenReturn(replayed);

        // when
        tested.process(context, metadata);

        // then
        verify(channel, times(1)).publish(ResponseState.REPLAYED);
    }

    @Test
    @DisplayName("UT process() when the operation throws a runtime exception should let it out unchanged")
    void process_whenOperationThrowsRuntimeException_shouldLetItOutUnchanged() {
        // given
        IllegalStateException thrown = new IllegalStateException("business blew up");
        OperationContext context = context(new ThrowingCallback(thrown));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(thrown);

        verify(operationManager, never()).complete(any(), any(), any());
        verify(eventListener, never()).onSuccess();
    }

    @Test
    @DisplayName("UT process() when the operation throws a checked exception should let it out unchanged")
    void process_whenOperationThrowsCheckedException_shouldLetItOutUnchanged() {
        // given
        Exception thrown = new Exception("checked blew up");
        OperationContext context = context(new ThrowingCallback(thrown));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(thrown);

        verify(operationManager, never()).complete(any(), any(), any());
        verify(eventListener, never()).onSuccess();
    }

    @Test
    @DisplayName("UT process() when the operation manager rejects the fingerprint should let the mismatch out without running the operation")
    void process_whenOperationManagerRejectsFingerprint_shouldLetMismatchOutWithoutRunningOperation() {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder()
                .fingerprintPolicy(mock(FingerprintPolicy.class))
                .build();
        FingerprintMismatchException thrown = new FingerprintMismatchException(null, "mismatch");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenThrow(thrown);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(thrown);

        assertThat(callback.calls).isZero();
        verify(operationManager, never()).complete(any(), any(), any());
        verify(eventListener, never()).onSuccess();
    }

    @Test
    @DisplayName("UT process() when the operation fails should tell the transport nothing")
    void process_whenOperationFails_shouldTellTransportNothing() {
        // given
        OperationContext context = context(new ThrowingCallback(new IllegalStateException("business blew up")));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isInstanceOf(IllegalStateException.class);

        // then
        verifyNoInteractions(channel);
    }

    @Test
    @DisplayName("UT process() when the transaction cannot be opened should fail as before the operation ran and tell the transport nothing")
    void process_whenTransactionCannotBeOpened_shouldFailAsBeforeRunAndTellTransportNothing() {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        CannotCreateTransactionException thrown = new CannotCreateTransactionException("no connection");

        when(transactionTemplate.execute(any())).thenThrow(thrown);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(EarlyFailureException.class)
                .hasMessageContaining(KEY.toString())
                .hasCause(thrown);

        assertThat(callback.calls).isZero();
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation throws should report the failure to the event listener")
    void process_whenOperationThrows_shouldReportFailureToEventListener() {
        // given
        OperationContext context = context(new ThrowingCallback(new IllegalStateException("business blew up")));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isInstanceOf(IllegalStateException.class);

        // then
        verify(eventListener, times(1)).onBusinessFailure();
        verify(eventListener, never()).onFailure(any());
        verify(eventListener, never()).onSuccess();
    }

    @Test
    @DisplayName("UT process() when starting the operation fails in the store should fail as before the operation ran")
    void process_whenStartingOperationFailsInStore_shouldFailAsBeforeRun() {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationStatusMismatchException mismatch = new OperationStatusMismatchException(KEY, OperationStatus.PROCESSED);

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenThrow(mismatch);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(EarlyFailureException.class)
                .hasCause(mismatch);

        assertThat(callback.calls).isZero();
        verify(operationManager, never()).complete(any(), any(), any());
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation manager throws a failure of the library should let that very failure out")
    void process_whenOperationManagerThrowsFailureOfLibrary_shouldLetThatVeryFailureOut() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationLockFailedException thrown =
                new OperationLockFailedException(KEY, new IllegalStateException("store down"));

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenThrow(thrown);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(thrown);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation manager throws a conflict refusal should let that very refusal out")
    void process_whenOperationManagerThrowsConflictRefusal_shouldLetThatVeryRefusalOut() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationInProgressException refusal = new OperationInProgressException("in progress");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenThrow(refusal);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(refusal);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation manager throws an error should let it out unchanged")
    void process_whenOperationManagerThrowsError_shouldLetItOutUnchanged() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        AssertionError error = new AssertionError("broken store");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata)).thenThrow(error);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(error);
        verify(eventListener, never()).onBusinessFailure();
        verify(eventListener, never()).onFailure(any());
    }

    @Test
    @DisplayName("UT process() when the operation is completed should report no failure")
    void process_whenOperationIsCompleted_shouldReportNoFailure() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh"));

        // when
        tested.process(context, metadata);

        // then
        verify(eventListener, never()).onBusinessFailure();
    }

    @Test
    @DisplayName("UT process() should complete the operation under the call site's own ttl")
    void process_shouldCompleteOperationUnderCallSitesOwnTtl() throws Throwable {
        // given
        Duration callSiteTtl = Duration.ofMinutes(30);
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().ttl(callSiteTtl).build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", callSiteTtl))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh"));

        // when
        Object result = tested.process(context, metadata);

        // then
        assertThat(result).isEqualTo("fresh");
        verify(operationManager, times(1)).complete(KEY, "fresh", callSiteTtl);
    }

    @Test
    @DisplayName("UT process() when it joined somebody else's transaction should refuse instead of running")
    void process_whenItJoinedSomebodyElsesTransaction_shouldRefuseInsteadOfRunning() {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInJoinedTransaction();

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isInstanceOf(ForeignTransactionException.class)
                .hasMessageContaining("must own its transaction");

        assertThat(callback.calls).isZero();
        verifyNoInteractions(operationManager);
    }

    @Test
    @DisplayName("UT process() when it joined somebody else's transaction should publish no state and count nothing")
    void process_whenItJoinedSomebodyElsesTransaction_shouldPublishNoStateAndCountNothing() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInJoinedTransaction();

        // when
        assertThatThrownBy(() -> tested.process(context, metadata)).isInstanceOf(ForeignTransactionException.class);

        // then
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when completing the operation fails should say its outcome was not recorded")
    void process_whenCompletingOperationFails_shouldSayItsOutcomeWasNotRecorded() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationStatusMismatchException mismatch = new OperationStatusMismatchException(KEY, OperationStatus.IN_PROCESS);

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL)).thenThrow(mismatch);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(ResultNotRecordedException.class)
                .hasMessageContaining(KEY.toString())
                .hasCause(mismatch);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when completing the operation throws an error should let that very error out unwrapped")
    void process_whenCompletingOperationThrowsError_shouldLetThatVeryErrorOutUnwrapped() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OutOfMemoryError error = new OutOfMemoryError("heap exhausted");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL)).thenThrow(error);

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(error);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation's nested call is refused should let the refusal out without counting a business failure")
    void process_whenOperationsNestedCallIsRefused_shouldLetRefusalOutWithoutCountingBusinessFailure() {
        // given
        NestedIdempotencyException refusal = new NestedIdempotencyException();
        OperationContext context = context(new ThrowingCallback(refusal));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(refusal);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation is interrupted should let the interruption out without counting a business failure")
    void process_whenOperationIsInterrupted_shouldLetInterruptionOutWithoutCountingBusinessFailure() {
        // given
        InterruptedException interruption = new InterruptedException("shutting down");
        OperationContext context = context(new ThrowingCallback(interruption));
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(interruption);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the operation fails on an interrupted thread should count no business failure and leave the flag set")
    void process_whenOperationFailsOnInterruptedThread_shouldCountNoBusinessFailureAndLeaveFlagSet() {
        // given
        IllegalStateException failure = new IllegalStateException("gateway call aborted");
        OperationContext context = context(() -> {
            Thread.currentThread().interrupt();
            throw failure;
        });
        OperationMetadata metadata = TestOperationMetadata.builder().build();

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata)).isSameAs(failure);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the transport fails to take the state should still answer and count the success")
    void process_whenTransportFailsToTakeState_shouldStillAnswerAndCountSuccess() throws Throwable {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        OperationDetail completed = detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh");

        runCallbackInTransaction();
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL)).thenReturn(completed);
        doThrow(new IllegalStateException("no request bound to thread")).when(channel).publish(ResponseState.TRANSIENT);

        // when
        Object result = tested.process(context, metadata);

        // then
        assertThat(result).isEqualTo("fresh");
        verify(eventListener).onSuccess();
        verify(eventListener, never()).onFailure(any());
    }

    @Test
    @DisplayName("UT process() when the commit of a replay fails should fail as before the operation ran")
    void process_whenCommitOfReplayFails_shouldFailAsBeforeRun() {
        // given
        RecordingCallback callback = new RecordingCallback("fresh");
        OperationContext context = context(callback);
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        TransactionSystemException commitFailure = new TransactionSystemException("commit failed");

        runCallbackThenFailCommit(commitFailure);
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.REPLAYED, "replayed"));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(EarlyFailureException.class)
                .hasCause(commitFailure);
        assertThat(callback.calls).isZero();
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the commit after the operation ran fails should say its outcome was not recorded")
    void process_whenCommitAfterOperationRanFails_shouldSayItsOutcomeWasNotRecorded() {
        // given
        OperationContext context = context(new RecordingCallback("fresh"));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        TransactionSystemException commitFailure = new TransactionSystemException("commit failed");

        runCallbackThenFailCommit(commitFailure);
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));
        when(operationManager.complete(KEY, "fresh", TTL))
                .thenReturn(detail(OperationStatus.PROCESSED, ResponseState.TRANSIENT, "fresh"));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(ResultNotRecordedException.class)
                .hasCause(commitFailure);
        verifyNoInteractions(channel, eventListener);
    }

    @Test
    @DisplayName("UT process() when the rollback after the operation threw fails should say its outcome was not recorded")
    void process_whenRollbackAfterOperationThrewFails_shouldSayItsOutcomeWasNotRecorded() {
        // given
        OperationContext context = context(new ThrowingCallback(new IllegalStateException("business blew up")));
        OperationMetadata metadata = TestOperationMetadata.builder().build();
        TransactionSystemException rollbackFailure = new TransactionSystemException("rollback failed");

        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            try {
                invocation.getArgument(0, TransactionCallback.class).doInTransaction(new SimpleTransactionStatus(true));
            } catch (RuntimeException e) {
                throw rollbackFailure;
            }
            throw new AssertionError("the callback was expected to throw");
        });
        when(operationManager.startOrReply(context, metadata))
                .thenReturn(detail(OperationStatus.IN_PROCESS, ResponseState.TRANSIENT, null));

        // when / then
        assertThatThrownBy(() -> tested.process(context, metadata))
                .isExactlyInstanceOf(ResultNotRecordedException.class)
                .hasCause(rollbackFailure);
        verify(eventListener, never()).onBusinessFailure();
        verifyNoInteractions(channel);
    }

    private void runCallbackInTransaction() {
        runCallbackIn(new SimpleTransactionStatus(true));
    }

    /**
     * The processor is handed a transaction it did not start - what happens when {@code @Idempotent} sits on
     * a method already running inside somebody else's transaction.
     */
    private void runCallbackInJoinedTransaction() {
        runCallbackIn(new SimpleTransactionStatus(false));
    }

    private void runCallbackIn(SimpleTransactionStatus status) {
        when(transactionTemplate.execute(any()))
                .thenAnswer(invocation -> invocation.getArgument(0, TransactionCallback.class).doInTransaction(status));
    }

    private void runCallbackThenFailCommit(TransactionSystemException commitFailure) {
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            invocation.getArgument(0, TransactionCallback.class).doInTransaction(new SimpleTransactionStatus(true));
            throw commitFailure;
        });
    }

    private OperationContext context(BusinessOperationCallback callback) {
        return new DefaultOperationContext(RESULT_TYPE, callback, KEY, "fingerprint");
    }

    private OperationDetail detail(OperationStatus status, ResponseState responseState, String result) {
        return new DefaultOperationDetail(KEY, status, result, responseState);
    }

    private static final class RecordingCallback implements BusinessOperationCallback {

        private final String result;
        private int calls;

        private RecordingCallback(String result) {
            this.result = result;
        }

        @Override
        public String call() {
            calls++;
            return result;
        }
    }

    private record ThrowingCallback(Throwable thrown) implements BusinessOperationCallback {

        @Override
        public String call() throws Throwable {
            throw thrown;
        }
    }

    private static TransactionTemplate template(Propagation propagation) {
        TransactionTemplate template = new TransactionTemplate(mock(PlatformTransactionManager.class));
        template.setPropagationBehavior(propagation.value());
        return template;
    }
}
