package io.github.dmitriyiliyov.idempify.core;

import io.github.dmitriyiliyov.idempify.core.cache.CachePropertiesHolder;
import io.github.dmitriyiliyov.idempify.core.cache.InMemoryCacheResponseRepositoryDecorator;
import io.github.dmitriyiliyov.idempify.core.config.*;
import io.github.dmitriyiliyov.idempify.core.conflict.ConflictHandlerProvider;
import io.github.dmitriyiliyov.idempify.core.conflict.DefaultConflictHandlerProvider;
import io.github.dmitriyiliyov.idempify.core.conflict.RejectConflictHandler;
import io.github.dmitriyiliyov.idempify.core.fingerprint.*;
import io.github.dmitriyiliyov.idempify.core.request.DelegatingKeyExtractor;
import io.github.dmitriyiliyov.idempify.core.request.KeyExtractor;
import io.github.dmitriyiliyov.idempify.core.request.RequestContext;
import io.github.dmitriyiliyov.idempify.core.request.RequestType;
import io.github.dmitriyiliyov.idempify.core.response.*;
import io.github.dmitriyiliyov.idempify.core.result.ResultDeserializer;
import io.github.dmitriyiliyov.idempify.core.result.ResultSerializer;
import io.github.dmitriyiliyov.idempify.core.result.ResultType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Checks what only a context can answer: which beans the module contributes, which of them a user bean
 * replaces, which foreign bean it cannot start without, and what the {@code idempify.*} switches decide.
 * <p>
 * Everything the module needs from other modules - the store, the (de)serializer, the state channel, the
 * transport's key extractor, a canonicalizer creator - is a stand-in here, since none of it is what these
 * tests judge.
 */
class IdempifyCoreAutoConfigurationIntegrationTest {

    private static final String DEFAULT_CONFIG_BEAN_NAME = IdempifyDefaults.DEFAULT_CONFIG_BEAN_NAME;
    private static final UUID KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID OTHER_KEY = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    private final ApplicationContextRunner contextRunner = contextRunnerWithEverything();

    @Test
    @DisplayName("IT autoConfiguration should be registered so that an application only adds the dependency")
    void autoConfiguration_shouldBeRegisteredSoThatApplicationOnlyAddsDependency() {
        // when
        Iterable<String> candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader());

        // then
        assertThat(candidates).contains(IdempifyCoreAutoConfiguration.class.getName());
    }

    @Test
    @DisplayName("IT context when required beans exist should register every default bean of the module")
    void context_whenRequiredBeansExist_shouldRegisterEveryDefaultBeanOfModule() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(IdempotencyConfigRegistry.class);
            assertThat(context).hasSingleBean(DefaultIdempotencyConfigRegistry.class);

            assertThat(context).hasSingleBean(ConflictHandlerProvider.class);
            assertThat(context).hasSingleBean(DefaultConflictHandlerProvider.class);

            assertThat(context).hasSingleBean(BodyCanonicalizerProvider.class);
            assertThat(context).hasSingleBean(DefaultBodyCanonicalizerProvider.class);

            assertThat(context).hasSingleBean(FingerprintPolicyProvider.class);
            assertThat(context).hasSingleBean(DefaultFingerprintPolicyProvider.class);

            assertThat(context).hasSingleBean(FingerprintMatcher.class);
            assertThat(context).hasSingleBean(DefaultFingerprintMatcher.class);

            assertThat(context).hasSingleBean(OperationMetadataCache.class);
            assertThat(context).hasSingleBean(DefaultOperationMetadataCache.class);

            assertThat(context).hasSingleBean(OperationMetadataManager.class);
            assertThat(context).hasSingleBean(DefaultOperationMetadataManager.class);

            assertThat(context).hasSingleBean(OperationMetadataResolver.class);
            assertThat(context).hasSingleBean(DefaultOperationMetadataResolver.class);

            assertThat(context).hasSingleBean(ResponseManager.class);
            assertThat(context).hasSingleBean(DefaultResponseManager.class);

            assertThat(context).hasSingleBean(BlockingOperationManager.class);
            assertThat(context).hasSingleBean(DefaultBlockingOperationManager.class);

            assertThat(context).hasSingleBean(DefaultOperationSerializer.class);
            assertThat(context).hasSingleBean(DefaultOperationDeserializer.class);
            assertThat(context).hasSingleBean(NonBlockingOperationSerializer.class);
            assertThat(context).hasSingleBean(NonBlockingOperationDeserializer.class);

            assertThat(context).hasSingleBean(LockTokenGenerator.class);
            assertThat(context).hasSingleBean(DefaultLockTokenGenerator.class);

            assertThat(context).hasSingleBean(NonBlockingOperationManager.class);
            assertThat(context).hasSingleBean(DefaultNonBlockingOperationManager.class);

            assertThat(context.getBeansOfType(TypeAwareIdempotentProcessor.class)).hasSize(3);
            assertThat(context).hasSingleBean(TransactionalBlockingIdempotentProcessor.class);
            assertThat(context).hasSingleBean(TransactionalNonBlockingIdempotentProcessor.class);
            assertThat(context).hasSingleBean(ExternalNonBlockingIdempotentProcessor.class);

            assertThat(context).hasSingleBean(DelegatingKeyExtractor.class);
            assertThat(context).hasSingleBean(DelegatingIdempotentProcessor.class);
            assertThat(context).hasSingleBean(LoggingIdempotentProcessorDecorator.class);

            assertThat(context).hasSingleBean(IdempifyCoreAutoConfiguration.IdempotentEntryPresenceCheck.class);
        });
    }

    @Test
    @DisplayName("IT context when the module is assembled should answer both entry points with the same resolver")
    void context_whenModuleIsAssembled_shouldAnswerBothEntryPointsWithSameResolver() {
        contextRunner.run(context -> {
            OperationMetadataResolver resolver = context.getBean(OperationMetadataResolver.class);

            OperationMetadata metadata = resolver.resolve(paymentMethod(), PaymentService.class);

            assertThat(metadata.getHeaderName()).isEqualTo(IdempifyDefaults.HEADER_NAME);
            assertThat(metadata.getTtl()).isEqualTo(Duration.parse(IdempifyDefaults.TTL_VALUE));
            assertThat(metadata.getProcessorType()).isEqualTo(ProcessorType.TRANSACTIONAL_NON_BLOCKING);
            assertThat(metadata.getConflictHandler()).isInstanceOf(RejectConflictHandler.class);
            assertThat(metadata.useFingerprint()).isTrue();
        });
    }

    @Test
    @DisplayName("IT context when the call site fingerprints should reach the canonicalizer the creators contributed")
    void context_whenCallSiteFingerprints_shouldReachCanonicalizerCreatorsContributed() {
        contextRunner.run(context -> {
            OperationMetadata metadata = context.getBean(OperationMetadataResolver.class)
                    .resolve(paymentMethod(), PaymentService.class);

            String fingerprint = metadata.getFingerprintPolicy().generate(request());

            assertThat(fingerprint).isNotBlank();
        });
    }

    @Test
    @DisplayName("IT context when another IdempotencyConfig bean exists should layer the named one under the call sites")
    void context_whenAnotherIdempotencyConfigBeanExists_shouldLayerNamedOneUnderCallSites() {
        contextRunner
                .withBean("paymentsIdempotencyConfig", IdempotencyConfig.class,
                        () -> IdempotencyConfig.builder().headerName("X-Payments-Key").build())
                .run(context -> {
                    OperationMetadata metadata = context.getBean(OperationMetadataResolver.class)
                            .resolve(paymentMethod(), PaymentService.class);

                    assertThat(metadata.getHeaderName()).isEqualTo(IdempifyDefaults.HEADER_NAME);
                });
    }

    @Test
    @DisplayName("IT context when no global config bean exists should fail to start")
    void context_whenNoGlobalConfigBeanExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.GLOBAL_CONFIG)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no OperationRepository exists should fail to start")
    void context_whenNoOperationRepositoryExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.OPERATION_REPOSITORY)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no ResultSerializer exists should fail to start")
    void context_whenNoResultSerializerExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.RESULT_SERIALIZER)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no ResultDeserializer exists should fail to start")
    void context_whenNoResultDeserializerExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.RESULT_DESERIALIZER)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no ResponseStateChannel exists should fail to start")
    void context_whenNoResponseStateChannelExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.STATE_CHANNEL)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasStackTraceContaining(ResponseStateChannel.class.getName());
                });
    }

    @Test
    @DisplayName("IT context when no TransactionTemplate exists should fail to start")
    void context_whenNoTransactionTemplateExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.TRANSACTION_TEMPLATE)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no Clock exists should fail to start")
    void context_whenNoClockExists_shouldFailToStart() {
        contextRunnerWithout(Dependency.CLOCK)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when no module contributes a BodyCanonicalizerCreator should say so and fail")
    void context_whenNoModuleContributesBodyCanonicalizerCreator_shouldSaySoAndFail() {
        contextRunnerWithout(Dependency.BODY_CANONICALIZER_CREATOR)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("At least one BodyCanonicalizerCreator must be registered");
                });
    }

    @Test
    @DisplayName("IT context when no transport contributes a KeyExtractor should say so and fail")
    void context_whenNoTransportContributesKeyExtractor_shouldSaySoAndFail() {
        contextRunnerWithout(Dependency.KEY_EXTRACTOR)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("At least one KeyExtractor must be registered");
                });
    }

    @Test
    @DisplayName("IT context when no module contributes an IdempotentEntry should say so and fail")
    void context_whenNoModuleContributesIdempotentEntry_shouldSaySoAndFail() {
        contextRunnerWithout(Dependency.ENTRY)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("No IdempotentEntry is registered");
                });
    }

    @Test
    @DisplayName("IT context when two transports claim the same request type should name both and fail")
    void context_whenTwoTransportsClaimSameRequestType_shouldNameBothAndFail() {
        contextRunner
                .withBean("anotherHttpKeyExtractor", KeyExtractor.class, TestKeyExtractor::new)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("Exactly one KeyExtractor must be registered for request type HTTP");
                });
    }

    @Test
    @DisplayName("IT context when no migration module is present should fall back to the migrator that does nothing")
    void context_whenNoMigrationModuleIsPresent_shouldFallBackToMigratorThatDoesNothing() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(IdempifySchemaMigrator.class);
            assertThat(context).hasSingleBean(NoopIdempifySchemaMigrator.class);
        });
    }

    @Test
    @DisplayName("IT context when existing IdempifySchemaMigrator bean should not register the no-op one")
    void context_whenExistingIdempifySchemaMigratorBean_shouldNotRegisterNoopOne() {
        IdempifySchemaMigrator own = () -> { };

        contextRunner
                .withBean(IdempifySchemaMigrator.class, () -> own)
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempifySchemaMigrator.class);
                    assertThat(context).doesNotHaveBean(NoopIdempifySchemaMigrator.class);
                    assertThat(context.getBean(IdempifySchemaMigrator.class)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when existing IdempotencyConfigRegistry bean should not register the default one")
    void context_whenExistingIdempotencyConfigRegistryBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(IdempotencyConfigRegistry.class, () -> mock(IdempotencyConfigRegistry.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempotencyConfigRegistry.class);
                    assertThat(context).doesNotHaveBean(DefaultIdempotencyConfigRegistry.class);
                });
    }

    @Test
    @DisplayName("IT context when existing ConflictHandlerProvider bean should not register the default one")
    void context_whenExistingConflictHandlerProviderBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(ConflictHandlerProvider.class, () -> mock(ConflictHandlerProvider.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(ConflictHandlerProvider.class);
                    assertThat(context).doesNotHaveBean(DefaultConflictHandlerProvider.class);
                });
    }

    @Test
    @DisplayName("IT context when existing BodyCanonicalizerProvider bean should not register the default one")
    void context_whenExistingBodyCanonicalizerProviderBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(BodyCanonicalizerProvider.class, () -> mock(BodyCanonicalizerProvider.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(BodyCanonicalizerProvider.class);
                    assertThat(context).doesNotHaveBean(DefaultBodyCanonicalizerProvider.class);
                });
    }

    @Test
    @DisplayName("IT context when existing FingerprintPolicyProvider bean should not register the default one")
    void context_whenExistingFingerprintPolicyProviderBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(FingerprintPolicyProvider.class, () -> mock(FingerprintPolicyProvider.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(FingerprintPolicyProvider.class);
                    assertThat(context).doesNotHaveBean(DefaultFingerprintPolicyProvider.class);
                });
    }

    @Test
    @DisplayName("IT context when existing FingerprintMatcher bean should not register the default one")
    void context_whenExistingFingerprintMatcherBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(FingerprintMatcher.class, () -> mock(FingerprintMatcher.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(FingerprintMatcher.class);
                    assertThat(context).doesNotHaveBean(DefaultFingerprintMatcher.class);
                });
    }

    @Test
    @DisplayName("IT context when existing OperationMetadataCache bean should not register the default one")
    void context_whenExistingOperationMetadataCacheBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(OperationMetadataCache.class, () -> mock(OperationMetadataCache.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(OperationMetadataCache.class);
                    assertThat(context).doesNotHaveBean(DefaultOperationMetadataCache.class);
                });
    }

    @Test
    @DisplayName("IT context when existing OperationMetadataManager bean should not register the default one")
    void context_whenExistingOperationMetadataManagerBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(OperationMetadataManager.class, () -> mock(OperationMetadataManager.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(OperationMetadataManager.class);
                    assertThat(context).doesNotHaveBean(DefaultOperationMetadataManager.class);
                });
    }

    @Test
    @DisplayName("IT context when existing OperationMetadataResolver bean should not register the default one")
    void context_whenExistingOperationMetadataResolverBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(OperationMetadataResolver.class, () -> mock(OperationMetadataResolver.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(OperationMetadataResolver.class);
                    assertThat(context).doesNotHaveBean(DefaultOperationMetadataResolver.class);
                });
    }

    @Test
    @DisplayName("IT context when existing ResponseManager bean should not register the default one")
    void context_whenExistingResponseManagerBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(ResponseManager.class, () -> mock(ResponseManager.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(ResponseManager.class);
                    assertThat(context).doesNotHaveBean(DefaultResponseManager.class);
                });
    }

    @Test
    @DisplayName("IT context when existing BlockingOperationManager bean should not register the default one")
    void context_whenExistingBlockingOperationManagerBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(BlockingOperationManager.class, () -> mock(BlockingOperationManager.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(BlockingOperationManager.class);
                    assertThat(context).doesNotHaveBean(DefaultBlockingOperationManager.class);
                });
    }

    @Test
    @DisplayName("IT context when existing LockTokenGenerator bean should not register the default one")
    void context_whenExistingLockTokenGeneratorBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(LockTokenGenerator.class, () -> mock(LockTokenGenerator.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(LockTokenGenerator.class);
                    assertThat(context).doesNotHaveBean(DefaultLockTokenGenerator.class);
                });
    }

    @Test
    @DisplayName("IT context when existing NonBlockingOperationManager bean should not register the default one")
    void context_whenExistingNonBlockingOperationManagerBean_shouldNotRegisterDefaultOne() {
        contextRunner
                .withBean(NonBlockingOperationManager.class, () -> mock(NonBlockingOperationManager.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(NonBlockingOperationManager.class);
                    assertThat(context).doesNotHaveBean(DefaultNonBlockingOperationManager.class);
                });
    }

    @Test
    @DisplayName("IT context when the application serves a processor type itself should not register the built-in one of that type")
    void context_whenApplicationServesProcessorTypeItself_shouldNotRegisterBuiltInOneOfThatType() {
        contextRunner
                .withBean(NonBlockingTestProcessor.class, NonBlockingTestProcessor::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(NonBlockingTestProcessor.class);
                    assertThat(context).doesNotHaveBean(TransactionalNonBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(TransactionalBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(ExternalNonBlockingIdempotentProcessor.class);
                });
    }

    @Test
    @DisplayName("IT context when the application serves the blocking type itself should not register the built-in blocking processor")
    void context_whenApplicationServesBlockingTypeItself_shouldNotRegisterBuiltInBlockingProcessor() {
        contextRunner
                .withBean(BlockingTestProcessor.class, BlockingTestProcessor::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(BlockingTestProcessor.class);
                    assertThat(context).doesNotHaveBean(TransactionalBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(TransactionalNonBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(ExternalNonBlockingIdempotentProcessor.class);
                });
    }

    @Test
    @DisplayName("IT context when the application serves the external type itself should not register the built-in external processor")
    void context_whenApplicationServesExternalTypeItself_shouldNotRegisterBuiltInExternalProcessor() {
        contextRunner
                .withBean(ExternalTestProcessor.class, ExternalTestProcessor::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(ExternalTestProcessor.class);
                    assertThat(context).doesNotHaveBean(ExternalNonBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(TransactionalBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(TransactionalNonBlockingIdempotentProcessor.class);
                });
    }

    @Test
    @DisplayName("IT context when the application declares its processor on a @Bean method should read the type off that method")
    void context_whenApplicationDeclaresProcessorOnBeanMethod_shouldReadTypeOffThatMethod() {
        contextRunner
                .withUserConfiguration(ApplicationProcessorConfiguration.class)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(TransactionalNonBlockingIdempotentProcessor.class);
                    assertThat(context).hasSingleBean(TransactionalBlockingIdempotentProcessor.class);
                });
    }

    @Test
    @DisplayName("IT context when a transport asks for the key extractor should hand over the delegating one")
    void context_whenTransportAsksForKeyExtractor_shouldHandOverDelegatingOne() {
        contextRunner.run(context -> {
            assertThat(context.getBeansOfType(KeyExtractor.class)).hasSize(2);
            assertThat(context.getBean(KeyExtractor.class)).isInstanceOf(DelegatingKeyExtractor.class);
        });
    }

    @Test
    @DisplayName("IT context when the application declares the key extractor dispatcher itself should not register the default one")
    void context_whenApplicationDeclaresKeyExtractorDispatcher_shouldNotRegisterDefaultOne() {
        KeyExtractor own = mock(KeyExtractor.class);

        contextRunner
                .withBean(IdempifyDefaults.DELEGATING_KEY_EXTRACTOR_BEAN_NAME, KeyExtractor.class, () -> own)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(DelegatingKeyExtractor.class);
                    assertThat(context.getBean(IdempifyDefaults.DELEGATING_KEY_EXTRACTOR_BEAN_NAME)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when the application declares the processor dispatcher itself should not register the default one")
    void context_whenApplicationDeclaresProcessorDispatcher_shouldNotRegisterDefaultOne() {
        IdempotentProcessor own = mock(IdempotentProcessor.class);

        contextRunner
                .withBean(IdempifyDefaults.DELEGATING_PROCESSOR_BEAN_NAME, IdempotentProcessor.class, () -> own)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(DelegatingIdempotentProcessor.class);
                    assertThat(context.getBean(IdempifyDefaults.DELEGATING_PROCESSOR_BEAN_NAME)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when the application declares the processor dispatcher itself should log and count failures around it")
    void context_whenApplicationDeclaresProcessorDispatcher_shouldLogAndCountFailuresAroundIt() {
        IdempotentProcessor own = mock(IdempotentProcessor.class);

        contextRunner
                .withBean(IdempifyDefaults.DELEGATING_PROCESSOR_BEAN_NAME, IdempotentProcessor.class, () -> own)
                .withBean(TestEntryPoint.class)
                .run(context -> {
                    IdempotentProcessor logging = context.getBean(TestEntryPoint.class).processor;
                    assertThat(logging).isExactlyInstanceOf(LoggingIdempotentProcessorDecorator.class);

                    IdempotentProcessor failureObserving = ((AbstractIdempotentProcessorDecorator) logging).delegate;
                    assertThat(failureObserving).isExactlyInstanceOf(FailureObservingIdempotentProcessorDecorator.class);

                    assertThat(((AbstractIdempotentProcessorDecorator) failureObserving).delegate).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when the dispatcher is asked for by its name should hand it over without decorators")
    void context_whenDispatcherIsAskedForByItsName_shouldHandItOverWithoutDecorators() {
        contextRunner.run(context -> assertThat(context.getBean(IdempifyDefaults.DELEGATING_PROCESSOR_BEAN_NAME))
                .isExactlyInstanceOf(DelegatingIdempotentProcessor.class));
    }

    @Test
    @DisplayName("IT context when an entry point is injected a processor by type should receive the decorated one")
    void context_whenEntryPointIsInjectedProcessorByType_shouldReceiveDecoratedOne() {
        contextRunner
                .withBean(TestEntryPoint.class)
                .run(context -> assertThat(context.getBean(TestEntryPoint.class).processor)
                        .isExactlyInstanceOf(LoggingIdempotentProcessorDecorator.class)
                        .isSameAs(context.getBean(IdempotentProcessor.class)));
    }

    @Test
    @DisplayName("IT context when the application's primary processor is named like the default one should hand over the application's")
    void context_whenApplicationPrimaryProcessorIsNamedLikeDefaultOne_shouldHandOverApplicationOne() {
        IdempotentProcessor own = mock(IdempotentProcessor.class);

        contextRunner
                .withBean(IdempifyDefaults.PROCESSOR_BEAN_NAME, IdempotentProcessor.class, () -> own,
                        definition -> definition.setPrimary(true))
                .withBean(TestEntryPoint.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(TestEntryPoint.class).processor).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when a transport contributes a key extractor should route its own requests to it")
    void context_whenTransportContributesKeyExtractor_shouldRouteItsOwnRequestsToIt() {
        contextRunner.run(context -> {
            KeyExtractor keyExtractor = context.getBean(KeyExtractor.class);

            UUID extracted = keyExtractor.extract(IdempifyDefaults.HEADER_NAME, request());

            assertThat(extracted).isEqualTo(KEY);
        });
    }

    @Test
    @DisplayName("IT context when an entry point asks for the processor should log outside the failure counting and dispatch inside it")
    void context_whenEntryPointAsksForProcessor_shouldLogOutsideFailureCountingAndDispatchInsideIt() {
        contextRunner.run(context -> {
            IdempotentProcessor logging = context.getBean(IdempotentProcessor.class);
            assertThat(logging).isExactlyInstanceOf(LoggingIdempotentProcessorDecorator.class);

            IdempotentProcessor failureObserving = ((AbstractIdempotentProcessorDecorator) logging).delegate;
            assertThat(failureObserving).isExactlyInstanceOf(FailureObservingIdempotentProcessorDecorator.class);

            IdempotentProcessor delegating = ((AbstractIdempotentProcessorDecorator) failureObserving).delegate;
            assertThat(delegating).isExactlyInstanceOf(DelegatingIdempotentProcessor.class);
        });
    }

    @Test
    @DisplayName("IT context when the application serves a processor type itself should route that type to it")
    void context_whenApplicationServesProcessorTypeItself_shouldRouteThatTypeToIt() {
        contextRunner
                .withBean(NonBlockingTestProcessor.class, NonBlockingTestProcessor::new)
                .run(context -> {
                    IdempotentProcessor processor = context.getBean(IdempotentProcessor.class);

                    Object result = processor.process(
                            new DefaultOperationContext(ResultType.ofClass(String.class), () -> "charged", KEY, null),
                            TestOperationMetadata.builder().processorType(ProcessorType.TRANSACTIONAL_NON_BLOCKING).build()
                    );

                    assertThat(result).isEqualTo("non-blocking");
                });
    }

    @Test
    @DisplayName("IT context when the application serves the blocking and the external type should route each type to its own processor")
    void context_whenApplicationServesBlockingAndExternalTypes_shouldRouteEachTypeToItsOwnProcessor() {
        contextRunner
                .withBean(BlockingTestProcessor.class, BlockingTestProcessor::new)
                .withBean(ExternalTestProcessor.class, ExternalTestProcessor::new)
                .run(context -> {
                    IdempotentProcessor processor = context.getBean(IdempotentProcessor.class);
                    OperationContext operationContext = new DefaultOperationContext(
                            ResultType.ofClass(String.class), () -> "charged", KEY, null
                    );

                    Object blocking = processor.process(
                            operationContext,
                            TestOperationMetadata.builder().processorType(ProcessorType.TRANSACTIONAL_BLOCKING).build()
                    );
                    Object external = processor.process(
                            operationContext,
                            TestOperationMetadata.builder().processorType(ProcessorType.EXTERNAL_NON_BLOCKING).build()
                    );

                    assertThat(blocking).isEqualTo("blocking");
                    assertThat(external).isEqualTo("external");
                });
    }

    @Test
    @DisplayName("IT context when caching is switched on should register the in-memory cache wrapper")
    void context_whenCachingIsSwitchedOn_shouldRegisterInMemoryCacheWrapper() {
        contextRunner
                .withPropertyValues("idempify.cache.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(ResponseRepositoryWrapper.class);

                    ResponseRepositoryWrapper wrapper = context.getBean(ResponseRepositoryWrapper.class);

                    assertThat(wrapper.wrap(mock(ResponseRepository.class)))
                            .isInstanceOf(InMemoryCacheResponseRepositoryDecorator.class);
                    assertThat(wrapper.getPriority())
                     .describedAs("the cache is what a lookup enters first")
                     .isEqualTo(Integer.MIN_VALUE);
                });
    }

    @Test
    @DisplayName("IT context when caching is switched on should bound the cache by the capacity the properties hold")
    void context_whenCachingIsSwitchedOn_shouldBoundCacheByCapacityPropertiesHold() {
        contextRunner
                .withPropertyValues("idempify.cache.enabled=true")
                .run(context -> {
                    CountingRepository backend = new CountingRepository();
                    ResponseRepository cache = context.getBean(ResponseRepositoryWrapper.class).wrap(backend);

                    cache.findByIdempotencyKey(KEY);
                    cache.findByIdempotencyKey(KEY);
                    assertThat(backend.lookups)
                            .describedAs("the key just looked up is remembered")
                            .isEqualTo(1);

                    cache.findByIdempotencyKey(OTHER_KEY);
                    cache.findByIdempotencyKey(KEY);

                    assertThat(backend.lookups)
                            .describedAs("a cache holding one entry forgets the first key when the second arrives")
                            .isEqualTo(3);
                });
    }

    @Test
    @DisplayName("IT context when nothing is said about caching should register no cache wrapper")
    void context_whenNothingIsSaidAboutCaching_shouldRegisterNoCacheWrapper() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ResponseRepositoryWrapper.class);
        });
    }

    @Test
    @DisplayName("IT context when caching is switched off should register no cache wrapper")
    void context_whenCachingIsSwitchedOff_shouldRegisterNoCacheWrapper() {
        contextRunner
                .withPropertyValues("idempify.cache.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ResponseRepositoryWrapper.class);
                });
    }

    @Test
    @DisplayName("IT context when the cache type is not in-memory should register no in-memory wrapper")
    void context_whenCacheTypeIsNotInMemory_shouldRegisterNoInMemoryWrapper() {
        contextRunner
                .withPropertyValues("idempify.cache.enabled=true", "idempify.cache.type=DISTRIBUTED")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ResponseRepositoryWrapper.class);
                });
    }

    @Test
    @DisplayName("IT context when caching is switched on but nobody holds the cache properties should fail to start")
    void context_whenCachingIsSwitchedOnButNobodyHoldsCacheProperties_shouldFailToStart() {
        contextRunnerWithout(Dependency.CACHE_PROPERTIES)
                .withPropertyValues("idempify.cache.enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("IT context when nothing else answers the hook should register the no-op listener")
    void context_whenNothingElseAnswersHook_shouldRegisterNoOpListener() {
        contextRunner
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdempotencyEventListener.class);
                    assertThat(context.getBean(IdempotencyEventListener.class))
                            .isSameAs(IdempotencyEventListener.NOOP);
                });
    }

    @Test
    @DisplayName("IT context when metrics are switched off should answer the hook with the no-op listener")
    void context_whenMetricsAreSwitchedOff_shouldAnswerHookWithNoOpListener() {
        contextRunner
                .withPropertyValues("idempify.metrics.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdempotencyEventListener.class);
                    assertThat(context.getBean(IdempotencyEventListener.class))
                            .isSameAs(IdempotencyEventListener.NOOP);
                });
    }

    @Test
    @DisplayName("IT context when metrics are switched off and the application brings a listener should keep that one")
    void context_whenMetricsAreSwitchedOffAndApplicationBringsListener_shouldKeepThatOne() {
        // given
        IdempotencyEventListener own = new RecordingEventListener();

        // when / then
        contextRunner
                .withPropertyValues("idempify.metrics.enabled=false")
                .withBean(IdempotencyEventListener.class, () -> own)
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempotencyEventListener.class);
                    assertThat(context.getBean(IdempotencyEventListener.class)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when metrics are asked for but no module answers should fail naming the property")
    void context_whenMetricsAreAskedForButNoModuleAnswers_shouldFailNamingProperty() {
        contextRunner
                .withPropertyValues("idempify.metrics.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure()
                            .hasStackTraceContaining("idempify.metrics.enabled")
                            .hasStackTraceContaining("MetricsIdempotencyEventListener");
                });
    }

    @Test
    @DisplayName("IT context when metrics are asked for and the application answers the hook should keep that listener")
    void context_whenMetricsAreAskedForAndApplicationAnswersHook_shouldKeepThatListener() {
        // given
        IdempotencyEventListener own = new RecordingEventListener();

        // when / then
        contextRunner
                .withPropertyValues("idempify.metrics.enabled=true")
                .withBean(IdempotencyEventListener.class, () -> own)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(IdempotencyEventListener.class)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when the application answers one hook should let the other one still refuse to start")
    void context_whenApplicationAnswersOneHook_shouldLetOtherOneStillRefuseToStart() {
        // given
        IdempotencyEventListener own = new RecordingEventListener();

        // when / then
        contextRunner
                .withPropertyValues("idempify.metrics.enabled=true", "idempify.cache.enabled=true")
                .withBean(IdempotencyEventListener.class, () -> own)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasStackTraceContaining("idempify.metrics.enabled");
                });
    }

    @Test
    @DisplayName("IT context when the application brings a listener of its own should not register the no-op one")
    void context_whenApplicationBringsListenerOfItsOwn_shouldNotRegisterNoOpOne() {
        // given
        IdempotencyEventListener own = new RecordingEventListener();

        // when / then
        contextRunner
                .withBean(IdempotencyEventListener.class, () -> own)
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempotencyEventListener.class);
                    assertThat(context.getBean(IdempotencyEventListener.class)).isSameAs(own);
                });
    }

    @Test
    @DisplayName("IT context when idempify is switched off should register nothing at all")
    void context_whenIdempifyIsSwitchedOff_shouldRegisterNothingAtAll() {
        contextRunner
                .withPropertyValues("idempify.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(IdempotencyConfigRegistry.class);
                    assertThat(context).doesNotHaveBean(OperationMetadataResolver.class);
                    assertThat(context).doesNotHaveBean(IdempotentProcessor.class);
                    assertThat(context).doesNotHaveBean(DelegatingKeyExtractor.class);
                });
    }

    @Test
    @DisplayName("IT context when idempify is switched on by hand should register the module all the same")
    void context_whenIdempifyIsSwitchedOnByHand_shouldRegisterModuleAllTheSame() {
        contextRunner
                .withPropertyValues("idempify.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(OperationMetadataResolver.class);
                    assertThat(context).hasSingleBean(LoggingIdempotentProcessorDecorator.class);
                });
    }

    private static ApplicationContextRunner contextRunnerWithEverything() {
        return contextRunnerWithout(null);
    }

    private static ApplicationContextRunner contextRunnerWithout(Dependency omitted) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(IdempifyCoreAutoConfiguration.class));
        for (Dependency dependency : Dependency.values()) {
            if (dependency != omitted) {
                runner = dependency.registerOn(runner);
            }
        }
        return runner;
    }

    /**
     * Stands in for an application's own listener - a class rather than a mock, so that the assertion reads
     * "this very bean" instead of "some listener".
     */
    private static final class RecordingEventListener implements IdempotencyEventListener {

        @Override
        public void onDuplicate() { }

        @Override
        public void onConflict() { }

        @Override
        public void onFingerprintMismatch() { }

        @Override
        public void onBusinessFailure() { }

        @Override
        public void onFailure(FailureType type) { }

        @Override
        public void onSuccess() { }

        @Override
        public void onExceptionallySuccess() { }
    }

    /**
     * Counts the lookups that reached it, so a test can tell a cache hit from a trip to the backend.
     */
    private static final class CountingRepository implements ResponseRepository {

        private int lookups;

        @Override
        public RawResponseContainer save(UUID idempotencyKey, String exceptionClassName, String response,
                                         Set<OperationStatus> onStatuses) {
            return container();
        }

        @Override
        public RawResponseContainer saveIfAbsent(UUID idempotencyKey, String exceptionClassName, String response,
                                                 Set<OperationStatus> onStatuses) {
            return container();
        }

        @Override
        public Optional<RawResponseContainer> findByIdempotencyKey(UUID idempotencyKey) {
            lookups++;
            return Optional.of(container());
        }

        private static RawResponseContainer container() {
            return new DefaultRawResponseContainer(
                    "raw-response",
                    "fingerprint",
                    Duration.ofHours(1).toMillis()
            );
        }
    }

    /**
     * What core expects to find in the context but never declares itself. Naming them one by one is what lets
     * a test say "everything but this one" without restating the other ten.
     */
    private enum Dependency {

        GLOBAL_CONFIG(runner -> runner.withBean(
                DEFAULT_CONFIG_BEAN_NAME, IdempotencyConfig.class,
                IdempifyCoreAutoConfigurationIntegrationTest::globalConfig)),
        OPERATION_REPOSITORY(runner -> runner.withBean(
                BlockingOperationRepository.class, () -> mock(BlockingOperationRepository.class))),
        NON_BLOCKING_REPOSITORY(runner -> runner.withBean(
                NonBlockingOperationRepository.class, () -> mock(NonBlockingOperationRepository.class))),
        RESPONSE_REPOSITORY(runner -> runner.withBean(ResponseRepository.class, () -> mock(ResponseRepository.class))),
        RESULT_SERIALIZER(runner -> runner.withBean(ResultSerializer.class, () -> mock(ResultSerializer.class))),
        RESULT_DESERIALIZER(runner -> runner.withBean(ResultDeserializer.class, () -> mock(ResultDeserializer.class))),
        RESPONSE_SERIALIZER(runner -> runner.withBean(ResponseSerializer.class, () -> mock(ResponseSerializer.class))),
        RESPONSE_DESERIALIZER(runner -> runner.withBean(
                ResponseDeserializer.class, () -> mock(ResponseDeserializer.class))),
        STATE_CHANNEL(runner -> runner.withBean(ResponseStateChannel.class, () -> mock(ResponseStateChannel.class))),
        TRANSACTION_TEMPLATE(runner -> runner.withBean(
                TransactionTemplate.class, () -> new TransactionTemplate(mock(PlatformTransactionManager.class)))),
        CLOCK(runner -> runner.withBean(Clock.class, TestClock::standingStill)),
        BODY_CANONICALIZER_CREATOR(runner -> runner.withBean(BodyCanonicalizerCreator.class, TestJsonCanonicalizerCreator::new)),
        KEY_EXTRACTOR(runner -> runner.withBean(KeyExtractor.class, TestKeyExtractor::new)),
        ENTRY(runner -> runner.withBean(IdempotentEntry.class, () -> mock(IdempotentEntry.class))),
        CACHE_PROPERTIES(runner -> runner.withBean(CachePropertiesHolder.class, TestCachePropertiesHolder::new));

        private final UnaryOperator<ApplicationContextRunner> registration;

        Dependency(UnaryOperator<ApplicationContextRunner> registration) {
            this.registration = registration;
        }

        private ApplicationContextRunner registerOn(ApplicationContextRunner runner) {
            return registration.apply(runner);
        }
    }

    /**
     * The global layer an application would hand over: complete, as {@link OperationMetadataManager} demands,
     * and fingerprinting the way the library does by default - through a canonicalizer, so that the creators
     * the context collected are on the path.
     */
    private static IdempotencyConfig globalConfig() {
        return IdempotencyConfig.builder()
                .headerName(IdempifyDefaults.HEADER_NAME)
                .ttl(Duration.parse(IdempifyDefaults.TTL_VALUE))
                .lockTtl(Duration.parse(IdempifyDefaults.LOCK_TTL_VALUE))
                .processorType(ProcessorType.valueOf(IdempifyDefaults.PROCESSOR_TYPE_NAME))
                .conflict(ConflictConfig.reject())
                .fingerprint(FingerprintConfig.defaults())
                .response(ResponseConfig.defaults())
                .build();
    }

    private static Method paymentMethod() throws NoSuchMethodException {
        return PaymentService.class.getMethod("pay");
    }

    private static RequestContext request() {
        return TestRequestContext.of("/payments", "POST", "{\"amount\":10}");
    }

    private static Response response() {
        return new DefaultResponse(200, "{}".getBytes(StandardCharsets.UTF_8), "application/json", null);
    }

    static class PaymentService {

        @Idempotent
        public void pay() { }
    }

    /**
     * Stands in for the interceptor of idempify-aop: takes the processor by type, through its constructor.
     */
    private static final class TestEntryPoint {

        private final IdempotentProcessor processor;

        TestEntryPoint(IdempotentProcessor processor) {
            this.processor = processor;
        }
    }

    /**
     * Stands in for the transport module, which is where the only {@link KeyExtractor} implementations live.
     */
    private static final class TestKeyExtractor implements KeyExtractor {

        @Override
        public UUID extract(String headerName, RequestContext context) {
            return KEY;
        }

        @Override
        public RequestType getRequestType() {
            return RequestType.HTTP;
        }
    }

    /**
     * Stands in for idempify-jackson: core declares the creator contract but reads no format itself.
     */
    private static final class TestJsonCanonicalizerCreator implements BodyCanonicalizerCreator {

        @Override
        public BodyCanonicalizer create(BodyCanonicalizerConfig config) {
            return bytes -> new String(bytes, StandardCharsets.UTF_8);
        }

        @Override
        public BodyFormat getFormat() {
            return BodyFormat.JSON;
        }
    }

    private static final class TestCachePropertiesHolder implements CachePropertiesHolder {

        @Override
        public String getName() {
            return "idempify";
        }

        @Override
        public int getCacheCapacity() {
            return 1;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationProcessorConfiguration {

        @Bean
        @ProvidesProcessorType(type = ProcessorType.TRANSACTIONAL_NON_BLOCKING)
        TypeAwareIdempotentProcessor applicationProcessor() {
            return new NonBlockingTestProcessor();
        }
    }

    @ProvidesProcessorType(type = ProcessorType.TRANSACTIONAL_BLOCKING)
    private static final class BlockingTestProcessor implements TypeAwareIdempotentProcessor {

        @Override
        public Object process(OperationContext context, OperationMetadata metadata) {
            return "blocking";
        }

        @Override
        public ProcessorType getType() {
            return ProcessorType.TRANSACTIONAL_BLOCKING;
        }
    }

    @ProvidesProcessorType(type = ProcessorType.EXTERNAL_NON_BLOCKING)
    private static final class ExternalTestProcessor implements TypeAwareIdempotentProcessor {

        @Override
        public Object process(OperationContext context, OperationMetadata metadata) {
            return "external";
        }

        @Override
        public ProcessorType getType() {
            return ProcessorType.EXTERNAL_NON_BLOCKING;
        }
    }

    @ProvidesProcessorType(type = ProcessorType.TRANSACTIONAL_NON_BLOCKING)
    private static final class NonBlockingTestProcessor implements TypeAwareIdempotentProcessor {

        @Override
        public Object process(OperationContext context, OperationMetadata metadata) {
            return "non-blocking";
        }

        @Override
        public ProcessorType getType() {
            return ProcessorType.TRANSACTIONAL_NON_BLOCKING;
        }
    }
}
