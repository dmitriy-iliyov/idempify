package io.github.dmitriyiliyov.idempify.cache.redis;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;
import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;
import io.github.dmitriyiliyov.idempify.core.cache.CacheEventListener;
import io.github.dmitriyiliyov.idempify.core.cache.CachePropertiesHolder;
import io.github.dmitriyiliyov.idempify.core.response.DefaultRawResponseContainer;
import io.github.dmitriyiliyov.idempify.core.response.RawResponseContainer;
import io.github.dmitriyiliyov.idempify.core.response.ResponseRepository;
import io.github.dmitriyiliyov.idempify.core.response.ResponseRepositoryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The module against a real Redis: live auto-configuration, live template with its own serializers, live
 * {@link RedisCacheResponseRepositoryDecorator}. Only what belongs to the core is stood in for - the
 * repository behind the cache and the holder of the {@code idempify.cache.*} properties.
 * <p>
 * Needs Docker, like the postgres integration test.
 */
@Testcontainers
class IdempifyRedisCacheComponentTest {

    private static final String CACHE_NAME = "idempify";
    private static final UUID IDEMPOTENCY_KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID OTHER_IDEMPOTENCY_KEY = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(IdempifyRedisCacheAutoConfiguration.class))
            .withPropertyValues("idempify.cache.enabled=true", "idempify.cache.type=DISTRIBUTED")
            .withBean(RedisConnectionFactory.class, IdempifyRedisCacheComponentTest::connectionFactory)
            .withBean(CacheEventListener.class, () -> CacheEventListener.NOOP)
            .withBean(CachePropertiesHolder.class, () -> new TestCachePropertiesHolder(CACHE_NAME));

    @BeforeEach
    void setUp() throws Exception {
        redis.execInContainer("redis-cli", "FLUSHALL");
    }

    @Test
    @DisplayName("CT findByIdempotencyKey() when the key repeats should answer from redis without reaching the repository")
    void findByIdempotencyKey_whenKeyRepeats_shouldAnswerFromRedisWithoutReachingRepository() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository(container(IDEMPOTENCY_KEY, "raw-response"));
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);

            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);
            Optional<RawResponseContainer> replayed = tested.findByIdempotencyKey(IDEMPOTENCY_KEY);

            assertThat(replayed).isPresent();
            assertThat(replayed.get().getResponse()).isEqualTo("raw-response");
            assertThat(replayed.get().getFingerprint()).isEqualTo("fingerprint");
            assertThat(replayed.get().getRemainingMillis()).isPositive().isLessThanOrEqualTo(Duration.ofHours(1).toMillis());
            assertThat(repository.keys).containsExactly(IDEMPOTENCY_KEY);
        });
    }

    @Test
    @DisplayName("CT findByIdempotencyKey() when the key has less time left than it was written with should report the key's own time")
    void findByIdempotencyKey_whenKeyHasLessTimeLeftThanItWasWrittenWith_shouldReportKeysOwnTime() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository(container(IDEMPOTENCY_KEY, "raw-response"));
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);
            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);
            redis.execInContainer("redis-cli", "PEXPIRE", redisKey(IDEMPOTENCY_KEY), "5000");

            Optional<RawResponseContainer> replayed = tested.findByIdempotencyKey(IDEMPOTENCY_KEY);

            assertThat(replayed).isPresent();
            assertThat(replayed.get().getRemainingMillis()).isPositive().isLessThanOrEqualTo(5_000L);
            assertThat(repository.keys).containsExactly(IDEMPOTENCY_KEY);
        });
    }

    @Test
    @DisplayName("CT findByIdempotencyKey() when the key has lost its ttl should not serve it but reach the repository")
    void findByIdempotencyKey_whenKeyHasLostItsTtl_shouldNotServeItButReachRepository() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository(container(IDEMPOTENCY_KEY, "raw-response"));
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);
            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);
            redis.execInContainer("redis-cli", "PERSIST", redisKey(IDEMPOTENCY_KEY));

            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);

            assertThat(repository.keys).containsExactly(IDEMPOTENCY_KEY, IDEMPOTENCY_KEY);
        });
    }

    @Test
    @DisplayName("CT findByIdempotencyKey() when the repository has nothing should keep answering empty")
    void findByIdempotencyKey_whenRepositoryHasNothing_shouldKeepAnsweringEmpty() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository();
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);

            assertThat(tested.findByIdempotencyKey(IDEMPOTENCY_KEY)).isEmpty();
            assertThat(tested.findByIdempotencyKey(IDEMPOTENCY_KEY)).isEmpty();
            assertThat(repository.keys).containsExactly(IDEMPOTENCY_KEY, IDEMPOTENCY_KEY);
        });
    }

    @Test
    @DisplayName("CT findByIdempotencyKey() with two keys should answer each under its own key")
    void findByIdempotencyKey_withTwoKeys_shouldAnswerEachUnderItsOwnKey() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository(
                    container(IDEMPOTENCY_KEY, "one"), container(OTHER_IDEMPOTENCY_KEY, "two"));
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);

            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);
            tested.findByIdempotencyKey(OTHER_IDEMPOTENCY_KEY);

            assertThat(tested.findByIdempotencyKey(IDEMPOTENCY_KEY).orElseThrow().getResponse())
                    .isEqualTo("one");
            assertThat(tested.findByIdempotencyKey(OTHER_IDEMPOTENCY_KEY).orElseThrow().getResponse())
                    .isEqualTo("two");
        });
    }

    @Test
    @DisplayName("CT saveIfAbsent() when the record has no response should leave redis empty until the next lookup caches it")
    void saveIfAbsent_whenRecordHasNoResponse_shouldLeaveRedisEmptyUntilNextLookupCachesIt() {
        // when / then
        runner.run(context -> {
            RecordingRepository repository = new RecordingRepository(container(IDEMPOTENCY_KEY, null));
            ResponseRepository tested = context.getBean(ResponseRepositoryWrapper.class).wrap(repository);

            tested.saveIfAbsent(IDEMPOTENCY_KEY, null, "replayed-response", OperationStatus.PROCESSED_STATUSES);
            assertThat(redis.execInContainer("redis-cli", "EXISTS", redisKey(IDEMPOTENCY_KEY)).getStdout().strip())
                    .isEqualTo("0");

            tested.findByIdempotencyKey(IDEMPOTENCY_KEY);
            Optional<RawResponseContainer> replayed = tested.findByIdempotencyKey(IDEMPOTENCY_KEY);

            assertThat(replayed).hasValueSatisfying(container ->
                    assertThat(container.getResponse()).isEqualTo("replayed-response"));
            assertThat(repository.keys).containsExactly(IDEMPOTENCY_KEY);
        });
    }

    private static RedisConnectionFactory connectionFactory() {
        LettuceConnectionFactory connectionFactory =
                new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        return connectionFactory;
    }

    private static String redisKey(UUID idempotencyKey) {
        return CACHE_NAME + ":" + idempotencyKey;
    }

    private static RawResponseContainer container(UUID idempotencyKey, String response) {
        return new DefaultRawResponseContainer(response, "fingerprint", Duration.ofHours(1).toMillis());
    }

    /**
     * Stands in for the store the cache sits in front of, writing down every key that reached it so a test
     * can tell a redis hit from a trip to the database.
     */
    private static final class RecordingRepository implements ResponseRepository {

        private final Map<UUID, RawResponseContainer> containers = new LinkedHashMap<>();
        private final List<UUID> keys = new ArrayList<>();

        private RecordingRepository(RawResponseContainer... containers) {
            UUID[] under = {IDEMPOTENCY_KEY, OTHER_IDEMPOTENCY_KEY};
            for (int i = 0; i < containers.length; i++) {
                if (containers[i] != null) {
                    this.containers.put(under[i], containers[i]);
                }
            }
        }

        @Override
        public RawResponseContainer save(UUID idempotencyKey, String exceptionClassName, String response,
                                         Set<OperationStatus> onStatuses) {
            RawResponseContainer saved =
                    new DefaultRawResponseContainer(response, "fingerprint", Duration.ofHours(1).toMillis());
            containers.put(idempotencyKey, saved);
            return saved;
        }

        @Override
        public RawResponseContainer saveIfAbsent(UUID idempotencyKey, String exceptionClassName, String response,
                                                 Set<OperationStatus> onStatuses) {
            RawResponseContainer stored = containers.get(idempotencyKey);
            if (stored == null) {
                throw new OperationStatusMismatchException(
                        "Operation (idempotencyKey=%s) has no completed record".formatted(idempotencyKey));
            }
            if (stored.getResponse() != null) {
                return stored;
            }
            RawResponseContainer filled = new DefaultRawResponseContainer(
                    response,
                    stored.getFingerprint(),
                    stored.getRemainingMillis()
            );
            containers.put(idempotencyKey, filled);
            return filled;
        }

        @Override
        public Optional<RawResponseContainer> findByIdempotencyKey(UUID idempotencyKey) {
            keys.add(idempotencyKey);
            return Optional.ofNullable(containers.get(idempotencyKey));
        }
    }
}
