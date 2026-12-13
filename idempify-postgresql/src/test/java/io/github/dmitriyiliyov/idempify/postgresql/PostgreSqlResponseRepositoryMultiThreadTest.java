package io.github.dmitriyiliyov.idempify.postgresql;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;
import io.github.dmitriyiliyov.idempify.core.RawOperation;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Repeats fill an empty row while the call that ran the operation is still writing its own answer, and whichever
 * comes first, the original has to be what stays. That holds only as long as looking for an answer and writing one
 * are a single step of the database. Every party writes on a connection of its own.
 */
@Testcontainers
class PostgreSqlResponseRepositoryMultiThreadTest {

    private static final long AN_HOUR = Duration.ofHours(1).toMillis();
    private static final int REPEATS = 7;
    private static final long WAIT_SECONDS = 30;

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcClient jdbcClient;
    private PostgreSqlResponseRepository tested;
    private PostgreSqlBlockingOperationRepository operations;

    @BeforeAll
    static void setUpDatabase() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUsername(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        Properties connectionProperties = new Properties();
        connectionProperties.setProperty("options", "-c lock_timeout=20000");
        dataSource.setConnectionProperties(connectionProperties);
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
        jdbcClient.sql("DELETE FROM idempotent_operations").update();
    }

    @RepeatedTest(20)
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("MT saveIfAbsent() when repeats race the original answer should never displace it")
    void saveIfAbsent_whenRepeatsRaceOriginalAnswer_shouldNeverDisplaceIt() throws Exception {
        // given
        UUID key = completedOperation();
        List<Callable<String>> writers = new ArrayList<>();
        writers.add(() -> tested.save(key, null, "original", OperationStatus.PROCESSED_STATUSES).getResponse());
        for (int i = 0; i < REPEATS; i++) {
            writers.add(repeat(key, "replayed-" + i));
        }

        // when
        List<String> answers = writeAtOnce(writers);

        // then
        assertThat(answers.getFirst()).as("what the original writer was handed").isEqualTo("original");
        assertThat(stored(key)).as("the answer on the row after the race").isEqualTo("original");
    }

    @RepeatedTest(20)
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("MT saveIfAbsent() when repeats fill an empty row at once should hand all of them the one answer kept")
    void saveIfAbsent_whenRepeatsFillEmptyRowAtOnce_shouldHandAllOfThemOneAnswerKept() throws Exception {
        // given
        UUID key = completedOperation();
        List<Callable<String>> writers = new ArrayList<>();
        for (int i = 0; i < REPEATS; i++) {
            writers.add(repeat(key, "replayed-" + i));
        }

        // when
        List<String> answers = writeAtOnce(writers);

        // then
        assertThat(stored(key)).as("the answer on the row after the race").startsWith("replayed-");
        assertThat(answers).as("what the repeats were handed").containsOnly(stored(key));
    }

    private Callable<String> repeat(UUID key, String response) {
        return () -> tested.saveIfAbsent(key, null, response, OperationStatus.PROCESSED_STATUSES).getResponse();
    }

    private List<String> writeAtOnce(List<Callable<String>> writers) throws Exception {
        CountDownLatch ready = new CountDownLatch(writers.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(writers.size(), named("writer"))) {
            for (Callable<String> writer : writers) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    await(start);
                    return writer.call();
                }));
            }
            assertThat(ready.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("every writer reached the gate").isTrue();

            start.countDown();
            List<String> answers = new ArrayList<>();
            for (Future<String> future : futures) {
                answers.add(future.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            return answers;
        }
    }

    private String stored(UUID key) {
        return tested.findByIdempotencyKey(key).orElseThrow().getResponse();
    }

    private UUID completedOperation() {
        UUID key = UUID.randomUUID();
        operations.saveIfAbsent(new RawOperation(
                key,
                OperationStatus.IN_PROCESS,
                true,
                null,
                null,
                "fingerprint",
                null,
                null
        ));
        operations.saveResultAndUpdateStatus(key, "result", OperationStatus.PROCESSED, AN_HOUR,
                OperationStatus.IN_PROCESS);
        return key;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch was never released");
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ie);
        }
    }

    private static ThreadFactory named(String name) {
        AtomicInteger created = new AtomicInteger();
        return runnable -> new Thread(runnable, name + "-" + created.getAndIncrement());
    }
}
