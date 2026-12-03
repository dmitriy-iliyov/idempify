package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.Idempotent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyKeyCheckUnitTest {

    @Mock
    RequestMappingHandlerMapping handlerMapping;

    @Mock
    RequestMappingHandlerMapping laterHandlerMapping;

    @Test
    @DisplayName("UT constructor when handlerMappings is null should throw NullPointerException")
    void constructor_whenHandlerMappingsIsNull_shouldThrowNullPointerException() {
        // when / then
        assertThatThrownBy(() -> new IdempotencyKeyCheck(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("handlerMappings cannot be null");
    }

    @Test
    @DisplayName("UT constructor when handlerMappings is empty should throw IllegalArgumentException")
    void constructor_whenHandlerMappingsIsEmpty_shouldThrowIllegalArgumentException() {
        // when / then
        assertThatThrownBy(() -> new IdempotencyKeyCheck(List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("handlerMappings cannot be empty");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when there are no endpoints should pass")
    void afterSingletonsInstantiated_whenThereAreNoEndpoints_shouldPass() {
        // given
        when(handlerMapping.getHandlerMethods()).thenReturn(Map.of());
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatCode(tested::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the key is a UUID from a header should pass")
    void afterSingletonsInstantiated_whenKeyIsUuidFromHeader_shouldPass() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyed"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatCode(tested::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the key comes from an expression but no parameter asks for it should pass")
    void afterSingletonsInstantiated_whenKeyComesFromExpressionButNoParameterAsksForIt_shouldPass() {
        // given
        givenEndpoints(handlerMapping, endpoint("expressionKeyed"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatCode(tested::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when a parameter asks for a key taken from an expression should name the endpoint and the expression")
    void afterSingletonsInstantiated_whenParameterAsksForKeyTakenFromExpression_shouldNameEndpointAndExpression() {
        // given
        givenEndpoints(handlerMapping, endpoint("expressionKeyedAskingForKey"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expressionKeyedAskingForKey")
                .hasMessageContaining("comes from the expression '#id', not from a header");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the parameter is not a UUID should name the endpoint and the type")
    void afterSingletonsInstantiated_whenParameterIsNotUuid_shouldNameEndpointAndType() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyedByString"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keyedByString")
                .hasMessageContaining("must be a UUID, but was java.lang.String");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the broken parameter stands between others should still fail")
    void afterSingletonsInstantiated_whenBrokenParameterStandsBetweenOthers_shouldStillFail() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyedByMiddleString"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keyedByMiddleString");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the broken endpoint belongs to a later mapping should still fail")
    void afterSingletonsInstantiated_whenBrokenEndpointBelongsToLaterMapping_shouldStillFail() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyed"));
        givenEndpoints(laterHandlerMapping, endpoint("keyedByString"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping, laterHandlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keyedByString");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the expression is blank should pass")
    void afterSingletonsInstantiated_whenExpressionIsBlank_shouldPass() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyedWithBlankExpression"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatCode(tested::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the parameter is an Optional of UUID should fail")
    void afterSingletonsInstantiated_whenParameterIsOptionalOfUuid_shouldFail() {
        // given
        givenEndpoints(handlerMapping, endpoint("keyedByOptional"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be a UUID, but was java.util.Optional");
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when an inherited generic parameter resolves to UUID should pass")
    void afterSingletonsInstantiated_whenInheritedGenericParameterResolvesToUuid_shouldPass() {
        // given
        givenEndpoints(handlerMapping, endpoint(new UuidKeyedController(), GenericController.class, "keyedByGeneric"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatCode(tested::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UT afterSingletonsInstantiated() when the broken endpoint follows healthy ones of its mapping should still fail")
    void afterSingletonsInstantiated_whenBrokenEndpointFollowsHealthyOnesOfItsMapping_shouldStillFail() {
        // given
        givenEndpoints(handlerMapping, endpoint("notIdempotent"), endpoint("keyed"), endpoint("keyedByString"));
        IdempotencyKeyCheck tested = new IdempotencyKeyCheck(List.of(handlerMapping));

        // when / then
        assertThatThrownBy(tested::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keyedByString");
    }

    private static void givenEndpoints(RequestMappingHandlerMapping handlerMapping, HandlerMethod... endpoints) {
        // ordered, since a case may depend on which endpoint is met first
        Map<RequestMappingInfo, HandlerMethod> handlerMethods = new LinkedHashMap<>();
        for (HandlerMethod endpoint : endpoints) {
            handlerMethods.put(RequestMappingInfo.paths("/" + endpoint.getMethod().getName()).build(), endpoint);
        }
        when(handlerMapping.getHandlerMethods()).thenReturn(handlerMethods);
    }

    private static HandlerMethod endpoint(String methodName) {
        return endpoint(new PaymentController(), PaymentController.class, methodName);
    }

    private static HandlerMethod endpoint(Object controller, Class<?> declaringClass, String methodName) {
        Method method = Arrays.stream(declaringClass.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow();
        return new HandlerMethod(controller, method);
    }

    static class PaymentController {

        @Idempotent
        public void keyed(@IdempotencyKey UUID idempotencyKey) { }

        @Idempotent(idempotencyKey = "#id")
        public void expressionKeyed(String id) { }

        @Idempotent(idempotencyKey = "#id")
        public void expressionKeyedAskingForKey(String id, @IdempotencyKey UUID idempotencyKey) { }

        @Idempotent
        public void keyedByString(@IdempotencyKey String idempotencyKey) { }

        @Idempotent
        public void keyedByMiddleString(String id, @IdempotencyKey String idempotencyKey, String note) { }

        @Idempotent(idempotencyKey = " ")
        public void keyedWithBlankExpression(@IdempotencyKey UUID idempotencyKey) { }

        @Idempotent
        public void keyedByOptional(@IdempotencyKey Optional<UUID> idempotencyKey) { }

        public void notIdempotent(String id) { }
    }

    static class GenericController<T> {

        @Idempotent
        public void keyedByGeneric(@IdempotencyKey T idempotencyKey) { }
    }

    static class UuidKeyedController extends GenericController<UUID> { }
}
