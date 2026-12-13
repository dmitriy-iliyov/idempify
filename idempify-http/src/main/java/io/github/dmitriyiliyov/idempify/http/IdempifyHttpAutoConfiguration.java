package io.github.dmitriyiliyov.idempify.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dmitriyiliyov.idempify.core.OperationMetadataResolver;
import io.github.dmitriyiliyov.idempify.core.config.ConditionalOnIdempifyEnabled;
import io.github.dmitriyiliyov.idempify.core.config.IdempotentEntry;
import io.github.dmitriyiliyov.idempify.core.fingerprint.FingerprintMatcher;
import io.github.dmitriyiliyov.idempify.core.request.KeyExtractor;
import io.github.dmitriyiliyov.idempify.core.request.RequestContextProvider;
import io.github.dmitriyiliyov.idempify.core.response.ResponseManager;
import io.github.dmitriyiliyov.idempify.core.response.ResponseStateChannel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.Clock;
import java.util.List;

@AutoConfiguration
@ConditionalOnIdempifyEnabled
@ConditionalOnWebApplication
public class IdempifyHttpAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(HttpKeyExtractor.class)
    public HttpKeyExtractor idempifyHttpKeyExtractor() {
        return new HttpKeyExtractor();
    }

    @Bean
    @ConditionalOnMissingBean
    public ResponseStateChannel idempifyHttpAttributesResponseStateChannel() {
        return new HttpAttributesResponseStateChannel();
    }

    @Bean
    public MappedInterceptor idempifyDispatchCompletionMarkingMappedInterceptor() {
        return new MappedInterceptor(
                new String[] {"/**"},
                new DispatchCompletionMarkingInterceptor()
        );
    }

    @Bean
    public HandlerExceptionResolver idempifyDispatchFailureMarkingResolver() {
        return new DispatchFailureMarkingResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    public IdempotentHandlerRegistry idempifyIdempotentHandlerRegistry(List<RequestMappingHandlerMapping> handlerMappings,
                                                                       ObjectProvider<IdempotentEntry> entries) {
        return new DefaultIdempotentHandlerRegistry(handlerMappings, entries.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    public IdempotentRequestMatcher idempifyIdempotentRequestMatcher(IdempotentHandlerRegistry handlerRegistry,
                                                                     OperationMetadataResolver metadataResolver) {
        return new DefaultIdempotentRequestMatcher(handlerRegistry, metadataResolver);
    }

    @Bean
    @ConditionalOnMissingBean
    public FilterRegistrationBean<OperationResponseFilter> idempifyOperationResponseFilterRegistrationBean(
            IdempotentRequestMatcher matcher,
            ResponseStateChannel channel,
            FingerprintMatcher fingerprintMatcher,
            KeyExtractor keyExtractor,
            ResponseManager responseManager,
            ObjectProvider<MappingJackson2HttpMessageConverter> jsonConverter,
            Clock clock
    ) {
        FilterRegistrationBean<OperationResponseFilter> registrationBean = new FilterRegistrationBean<>();
        registrationBean.setFilter(
                new OperationResponseFilter(
                        matcher,
                        channel,
                        fingerprintMatcher,
                        keyExtractor,
                        responseManager,
                        problemMapper(jsonConverter),
                        clock
                )
        );
        registrationBean.setOrder(Ordered.LOWEST_PRECEDENCE);
        registrationBean.addUrlPatterns("/*");
        return registrationBean;
    }

    private ObjectMapper problemMapper(ObjectProvider<MappingJackson2HttpMessageConverter> jsonConverter) {
        MappingJackson2HttpMessageConverter converter = jsonConverter.getIfUnique();
        return converter != null ? converter.getObjectMapper() : Jackson2ObjectMapperBuilder.json().build();
    }

    @Bean
    @ConditionalOnMissingBean
    public RequestContextProvider idempifyHttpRequestContextProvider() {
        return new HttpRequestContextProvider();
    }

    @Bean
    @ConditionalOnMissingBean
    public IdempifyControllerAdvice idempifyControllerAdvice(Clock clock) {
        return new IdempifyControllerAdvice(clock);
    }

    @Bean
    @ConditionalOnMissingBean
    public IdempotencyKeyArgumentResolver idempotencyKeyArgumentResolver(OperationMetadataResolver operationMetadataResolver,
                                                                         HttpKeyExtractor keyExtractor) {
        return new IdempotencyKeyArgumentResolver(operationMetadataResolver, keyExtractor);
    }

    @Bean
    public WebMvcConfigurer idempifyArgumentResolverWebMvcConfigurer(IdempotencyKeyArgumentResolver argumentResolver) {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(argumentResolver);
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public IdempotencyKeyCheck idempotencyKeyCheck(List<RequestMappingHandlerMapping> handlerMappings) {
        return new IdempotencyKeyCheck(handlerMappings);
    }
}
