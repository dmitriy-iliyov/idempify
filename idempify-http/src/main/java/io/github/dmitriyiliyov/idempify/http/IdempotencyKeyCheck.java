package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.Idempotent;
import io.github.dmitriyiliyov.idempify.core.StringUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.MethodParameter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class IdempotencyKeyCheck implements SmartInitializingSingleton {

    private final List<RequestMappingHandlerMapping> handlerMappings;

    public IdempotencyKeyCheck(List<RequestMappingHandlerMapping> handlerMappings) {
        this.handlerMappings = Objects.requireNonNull(handlerMappings, "handlerMappings cannot be null");
        if (handlerMappings.isEmpty()) {
            throw new IllegalArgumentException("handlerMappings cannot be empty");
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (RequestMappingHandlerMapping handlerMapping : handlerMappings) {
            for (HandlerMethod method : handlerMapping.getHandlerMethods().values()) {
                if (method.hasMethodAnnotation(Idempotent.class)) {
                    Idempotent annotation = method.getMethodAnnotation(Idempotent.class);
                    for (MethodParameter parameter : method.getMethodParameters()) {
                        if (parameter.hasParameterAnnotation(IdempotencyKey.class)) {
                            if (!StringUtils.isBlank(annotation.idempotencyKey())) {
                                throw new IllegalStateException("""
                                        Endpoint %s has an @IdempotencyKey parameter, but its key comes from the \
                                        expression '%s', not from a header: @IdempotencyKey only reads the key from a header\
                                        """.formatted(method, annotation.idempotencyKey())
                                );
                            }
                            if (!UUID.class.equals(parameter.getParameterType())) {
                                throw new IllegalStateException(
                                        "@IdempotencyKey parameter of endpoint %s must be a UUID, but was %s"
                                                .formatted(method, parameter.getParameterType().getName())
                                );
                            }
                        }
                    }
                } else {
                    for (MethodParameter parameter : method.getMethodParameters()) {
                        if (parameter.hasParameterAnnotation(IdempotencyKey.class)) {
                            throw new IllegalStateException("""
                                    Endpoint %s has an @IdempotencyKey parameter, but is not annotated with @Idempotent: \
                                    either add @Idempotent to the method or remove @IdempotencyKey from the parameter\
                                    """.formatted(method)
                            );
                        }
                    }
                }
            }
        }
    }
}
