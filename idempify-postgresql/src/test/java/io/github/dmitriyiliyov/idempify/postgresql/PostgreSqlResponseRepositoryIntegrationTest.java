package io.github.dmitriyiliyov.idempify.postgresql;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;
import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;
import io.github.dmitriyiliyov.idempify.core.RawNonBlockingOperation;
import io.github.dmitriyiliyov.idempify.core.RawOperation;
import io.github.dmitriyiliyov.idempify.core.response.RawResponseContainer;
import io.github.dmitriyiliyov.idempify.core.result.ResultType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The answer is written onto the row the operation already occupies, so the write is conditional on that
 * operation having completed: a row still running, or none at all, must not collect somebody's answer. Nor must a
 * row whose outcome is not the one the answer was made from - a kept failure takes only the answer to a failure of
 * its class, a result only the answer to no failure at all. The read hands back the time the record has left as
 * well, because that is what a cache in front of this store counts its own lifetime from.
 */
@Testcontainers
class PostgreSqlResponseRepositoryIntegrationTest {

    private static final long AN_HOUR = Duration.ofHours(1).toMillis();
    private static final long TOLERANCE = Duration.ofMinutes(1).toMillis();
    private static final long FIVE_MINUTES = Duration.ofMinutes(5).toMillis();
    private static final String KEPT_FAILURE = CardDeclinedException.class.getName();
    private static final String OTHER_FAILURE = IllegalStateException.class.getName();

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcClient jdbcClient;
    private PostgreSqlResponseRepository tested;
    private PostgreSqlBlockingOperationRepository operations;
    private PostgreSqlNonBlockingOperationRepository nonBlockingOperations;

    @BeforeAll
    static void setUpDatabase() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUsername(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        try {
            jdbcClient.sql(new ClassPathResource("db/idempify/postgresql/V1__create_operation_table.sql")
                    .getContentAsString(StandardCharsets.UTF_8)).update();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @BeforeEach
    void setUp() {
        tested = new PostgreSqlResponseRepository(jdbcClient);
        operations = new PostgreSqlBlockingOperationRepository(jdbcClient);
        nonBlockingOperations = new PostgreSqlNonBlockingOperationRepository(jdbcClient);
        jdbcClient.sql("DELETE FROM idempotent_operations").update();
    }

    @Test
    @DisplayName("IT constructor() when jdbcClient is null should throw NullPointerException")
    void constructor_whenJdbcClientIsNull_shouldThrowNullPointerException() {
        // when / then
        assertThatThrownBy(() -> new PostgreSqlResponseRepository(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("jdbcClient cannot be null");
    }

    @Test
    @DisplayName("IT save() when the operation has completed should write the answer onto its row")
    void save_whenOperationHasCompleted_shouldWriteAnswerOntoItsRow() {
        // given
        UUID key = completedOperation();

        // when
        RawResponseContainer result = tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);

        // then
        assertThat(result.getResponse()).isEqualTo("raw-response");
        assertThat(result.getFingerprint()).isEqualTo("fingerprint");
        assertThat(result.getRemainingMillis()).isNotNull();
    }

    @Test
    @DisplayName("IT save() should hand back the record as it now stands so a cache can bound its own copy")
    void save_shouldHandBackRecordAsItNowStandsSoCacheCanBoundItsOwnCopy() {
        // given
        UUID key = completedOperation();

        // when
        RawResponseContainer result = tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);

        // then
        assertThat(result.getRemainingMillis()).isBetween(AN_HOUR - TOLERANCE, AN_HOUR);
    }

    @Test
    @DisplayName("IT save() when the operation is still running should throw and leave the row without an answer")
    void save_whenOperationIsStillRunning_shouldThrowAndLeaveRowWithoutAnswer() {
        // given
        UUID key = UUID.randomUUID();
        operations.saveIfAbsent(claim(key));

        // when / then
        assertThatThrownBy(() -> tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(tested.findByIdempotencyKey(key))
                .hasValueSatisfying(container -> assertThat(container.getResponse()).isNull());
    }

    @Test
    @DisplayName("IT save() when no row is stored under the key should throw")
    void save_whenNoRowIsStoredUnderKey_shouldThrow() {
        // given
        UUID key = UUID.randomUUID();

        // when / then
        assertThatThrownBy(() -> tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
    }

    @Test
    @DisplayName("IT save() when a replay filled the row first should replace its answer")
    void save_whenReplayFilledRowFirst_shouldReplaceItsAnswer() {
        // given
        UUID key = completedOperation();
        tested.saveIfAbsent(key, null, "replayed-response", OperationStatus.PROCESSED_STATUSES);

        // when
        RawResponseContainer result = tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);

        // then
        assertThat(result.getResponse()).isEqualTo("raw-response");
        assertThat(row(key)).containsEntry("response", "raw-response");
    }

    @Test
    @DisplayName("IT save() when the row keeps a failure of the same class should write the answer onto it")
    void save_whenRowKeepsFailureOfSameClass_shouldWriteAnswerOntoIt() {
        // given
        UUID key = failedOperation();

        // when
        RawResponseContainer result = tested.save(
                key,
                KEPT_FAILURE,
                "raw-response",
                OperationStatus.PROCESSED_STATUSES
        );

        // then
        assertThat(result.getResponse()).isEqualTo("raw-response");
        assertThat(result.getFingerprint()).isEqualTo("fingerprint");
        assertThat(result.getRemainingMillis()).isBetween(AN_HOUR - TOLERANCE, AN_HOUR);
        assertThat(row(key))
                .containsEntry("response", "raw-response")
                .containsEntry("status", OperationStatus.EXCEPTIONALLY_PROCESSED.name())
                .containsEntry("exception_class_name", KEPT_FAILURE);
    }

    @Test
    @DisplayName("IT save() when the row keeps a failure of another class should throw and leave the row untouched")
    void save_whenRowKeepsFailureOfAnotherClass_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.save(key, OTHER_FAILURE, "raw-response", OperationStatus.PROCESSED_STATUSES))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT save() when the row keeps a failure and the answer comes from none should throw and leave the row untouched")
    void save_whenRowKeepsFailureAndAnswerComesFromNone_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT save() when the row holds a result and the answer comes from a failure should throw and leave the row untouched")
    void save_whenRowHoldsResultAndAnswerComesFromFailure_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = completedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.save(key, OTHER_FAILURE, "raw-response", OperationStatus.PROCESSED_STATUSES))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT save() when the row stands in a status that is not accepted should throw and leave it untouched")
    void save_whenRowStandsInStatusThatIsNotAccepted_shouldThrowAndLeaveItUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.save(key, KEPT_FAILURE, "raw-response", Set.of(OperationStatus.PROCESSED)))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the completed row has no answer should fill it and hand back the record")
    void saveIfAbsent_whenCompletedRowHasNoAnswer_shouldFillItAndHandBackRecord() {
        // given
        UUID key = completedOperation();

        // when
        RawResponseContainer result = tested.saveIfAbsent(
                key,
                null,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        );

        // then
        assertThat(result.getResponse()).isEqualTo("replayed-response");
        assertThat(result.getFingerprint()).isEqualTo("fingerprint");
        assertThat(result.getRemainingMillis()).isBetween(AN_HOUR - TOLERANCE, AN_HOUR);
        assertThat(row(key)).containsEntry("response", "replayed-response");
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row already has an answer should keep it and hand it back")
    void saveIfAbsent_whenRowAlreadyHasAnswer_shouldKeepItAndHandItBack() {
        // given
        UUID key = completedOperation();
        tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);
        Map<String, Object> before = row(key);

        // when
        RawResponseContainer result = tested.saveIfAbsent(
                key,
                null,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        );

        // then
        assertThat(result.getResponse()).isEqualTo("raw-response");
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when it fills the row should leave its expiry and its fingerprint untouched")
    void saveIfAbsent_whenItFillsRow_shouldLeaveItsExpiryAndItsFingerprintUntouched() {
        // given
        UUID key = completedOperation();
        Map<String, Object> before = row(key);

        // when
        tested.saveIfAbsent(key, null, "replayed-response", OperationStatus.PROCESSED_STATUSES);

        // then
        assertThat(before.get("expires_at")).isNotNull();
        assertThat(row(key))
                .containsEntry("expires_at", before.get("expires_at"))
                .containsEntry("fingerprint", "fingerprint");
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the operation is still running should throw and leave the row untouched")
    void saveIfAbsent_whenOperationIsStillRunning_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = UUID.randomUUID();
        operations.saveIfAbsent(claim(key));
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                null,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when no row is stored under the key should throw and create none")
    void saveIfAbsent_whenNoRowIsStoredUnderKey_shouldThrowAndCreateNone() {
        // given
        UUID key = UUID.randomUUID();

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                null,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(tested.findByIdempotencyKey(key)).isEmpty();
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row keeps a failure of the same class should write the answer onto it")
    void saveIfAbsent_whenRowKeepsFailureOfSameClass_shouldWriteAnswerOntoIt() {
        // given
        UUID key = failedOperation();

        // when
        RawResponseContainer result = tested.saveIfAbsent(
                key,
                KEPT_FAILURE,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        );

        // then
        assertThat(result.getResponse()).isEqualTo("replayed-response");
        assertThat(result.getFingerprint()).isEqualTo("fingerprint");
        assertThat(result.getRemainingMillis()).isBetween(AN_HOUR - TOLERANCE, AN_HOUR);
        assertThat(row(key))
                .containsEntry("response", "replayed-response")
                .containsEntry("status", OperationStatus.EXCEPTIONALLY_PROCESSED.name())
                .containsEntry("exception_class_name", KEPT_FAILURE);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row keeps a failure of another class should throw and leave the row untouched")
    void saveIfAbsent_whenRowKeepsFailureOfAnotherClass_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                OTHER_FAILURE,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row keeps a failure and the answer comes from none should throw and leave the row untouched")
    void saveIfAbsent_whenRowKeepsFailureAndAnswerComesFromNone_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                null,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row holds a result and the answer comes from a failure should throw and leave the row untouched")
    void saveIfAbsent_whenRowHoldsResultAndAnswerComesFromFailure_shouldThrowAndLeaveRowUntouched() {
        // given
        UUID key = completedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                OTHER_FAILURE,
                "replayed-response",
                OperationStatus.PROCESSED_STATUSES
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT saveIfAbsent() when the row stands in a status that is not accepted should throw and leave it untouched")
    void saveIfAbsent_whenRowStandsInStatusThatIsNotAccepted_shouldThrowAndLeaveItUntouched() {
        // given
        UUID key = failedOperation();
        Map<String, Object> before = row(key);

        // when / then
        assertThatThrownBy(() -> tested.saveIfAbsent(
                key,
                KEPT_FAILURE,
                "replayed-response",
                Set.of(OperationStatus.PROCESSED)
        ))
                .isInstanceOf(OperationStatusMismatchException.class)
                .hasMessageContaining(key.toString());
        assertThat(row(key)).isEqualTo(before);
    }

    @Test
    @DisplayName("IT findByIdempotencyKey() when the answer was written should read it back with the time it has left")
    void findByIdempotencyKey_whenAnswerWasWritten_shouldReadItBackWithTimeItHasLeft() {
        // given
        UUID key = completedOperation();
        RawResponseContainer saved = tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);

        // when
        Optional<RawResponseContainer> result = tested.findByIdempotencyKey(key);

        // then
        assertThat(result).hasValueSatisfying(container -> {
            assertThat(container.getResponse()).isEqualTo(saved.getResponse());
            assertThat(container.getFingerprint()).isEqualTo(saved.getFingerprint());
            assertThat(container.getRemainingMillis()).isBetween(AN_HOUR - TOLERANCE, saved.getRemainingMillis());
        });
    }

    @Test
    @DisplayName("IT findByIdempotencyKey() when the record has expired should read it back with no time left")
    void findByIdempotencyKey_whenRecordHasExpired_shouldReadItBackWithNoTimeLeft() {
        // given
        UUID key = completedOperation(-AN_HOUR);
        tested.save(key, null, "raw-response", OperationStatus.PROCESSED_STATUSES);

        // when
        Optional<RawResponseContainer> result = tested.findByIdempotencyKey(key);

        // then
        assertThat(result).hasValueSatisfying(container -> {
            assertThat(container.getResponse()).isEqualTo("raw-response");
            assertThat(container.getRemainingMillis()).isNegative();
        });
    }

    @Test
    @DisplayName("IT findByIdempotencyKey() when the operation has not answered yet should read the record with an empty response")
    void findByIdempotencyKey_whenOperationHasNotAnsweredYet_shouldReadRecordWithEmptyResponse() {
        // given
        UUID key = UUID.randomUUID();
        operations.saveIfAbsent(claim(key));

        // when
        Optional<RawResponseContainer> result = tested.findByIdempotencyKey(key);

        // then
        assertThat(result).hasValueSatisfying(container -> {
            assertThat(container.getResponse()).isNull();
            assertThat(container.getRemainingMillis()).isNull();
            assertThat(container.getFingerprint()).isEqualTo("fingerprint");
        });
    }

    @Test
    @DisplayName("IT findByIdempotencyKey() when no row is stored under the key should return an empty optional")
    void findByIdempotencyKey_whenNoRowIsStoredUnderKey_shouldReturnEmptyOptional() {
        // when / then
        assertThat(tested.findByIdempotencyKey(UUID.randomUUID())).isEmpty();
    }

    private static Map<String, Object> row(UUID idempotencyKey) {
        return jdbcClient.sql("SELECT * FROM idempotent_operations WHERE idempotency_key = ?")
                .params(idempotencyKey)
                .query()
                .singleRow();
    }

    private UUID completedOperation() {
        return completedOperation(AN_HOUR);
    }

    private UUID completedOperation(long ttlMillis) {
        UUID key = UUID.randomUUID();
        operations.saveIfAbsent(claim(key));
        operations.saveResultAndUpdateStatus(key, "result", OperationStatus.PROCESSED, ttlMillis,
                OperationStatus.IN_PROCESS);
        return key;
    }

    private UUID failedOperation() {
        UUID key = UUID.randomUUID();
        UUID lockToken = UUID.randomUUID();
        nonBlockingOperations.lockOrSaveAndLock(nonBlockingClaim(key, lockToken), FIVE_MINUTES);
        nonBlockingOperations.saveExceptionAndUpdateStatusByLockToken(key, "card declined",
                ResultType.ofClass(CardDeclinedException.class), OperationStatus.EXCEPTIONALLY_PROCESSED, AN_HOUR,
                lockToken, OperationStatus.IN_PROCESS);
        return key;
    }

    private static RawOperation claim(UUID idempotencyKey) {
        return new RawOperation(
                idempotencyKey,
                OperationStatus.IN_PROCESS,
                true,
                null,
                null,
                "fingerprint",
                null,
                Instant.now().truncatedTo(ChronoUnit.MICROS)
        );
    }

    private static RawNonBlockingOperation nonBlockingClaim(UUID idempotencyKey, UUID lockToken) {
        return new RawNonBlockingOperation(
                idempotencyKey,
                OperationStatus.IN_PROCESS,
                false,
                null,
                null,
                null,
                "fingerprint",
                null,
                null,
                lockToken,
                null
        );
    }

    /**
     * Nested, so that its binary name differs from its canonical one: the store and the transport have to agree on
     * which of the two they write.
     */
    private static final class CardDeclinedException extends RuntimeException { }
}
