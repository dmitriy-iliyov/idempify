package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.OperationMetadata;
import io.github.dmitriyiliyov.idempify.core.OperationMetadataResolver;
import io.github.dmitriyiliyov.idempify.core.request.KeyExtractor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.Objects;

public class IdempotencyKeyArgumentResolver implements HandlerMethodArgumentResolver {

    private final OperationMetadataResolver operationMetadataResolver;
    private final KeyExtractor keyExtractor;

    public IdempotencyKeyArgumentResolver(OperationMetadataResolver operationMetadataResolver,
                                          KeyExtractor keyExtractor) {
        this.operationMetadataResolver = Objects.requireNonNull(operationMetadataResolver, "operationMetadataResolver cannot be null");
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor cannot be null");
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(IdempotencyKey.class);
    }

    @Nullable
    @Override
    public Object resolveArgument(@NonNull MethodParameter parameter,
                                  @Nullable ModelAndViewContainer mavContainer,
                                  @NonNull NativeWebRequest webRequest,
                                  @Nullable WebDataBinderFactory binderFactory) throws Exception {
        OperationMetadata operationMetadata = operationMetadataResolver.resolve(
                parameter.getMethod(), parameter.getMethod().getDeclaringClass()
        );
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            throw new IllegalStateException(
                    "@IdempotencyKey requires a servlet request, but %s carries none".formatted(webRequest)
            );
        }
        return keyExtractor.extract(
                operationMetadata.getHeaderName(),
                new HttpRequestContext(request)
        );
    }
}
