package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.OperationMetadataResolver;
import io.github.dmitriyiliyov.idempify.core.request.KeyExtractor;
import io.github.dmitriyiliyov.idempify.core.request.RequestContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.ServletWebRequest;

import java.lang.reflect.Method;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyKeyArgumentResolverUnitTest {

    private static final String HEADER_NAME = "X-Payment-Key";
    private static final UUID KEY = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    @Mock
    OperationMetadataResolver operationMetadataResolver;

    @Mock
    KeyExtractor keyExtractor;

    @InjectMocks
    IdempotencyKeyArgumentResolver tested;

    @Test
    @DisplayName("UT constructor when operationMetadataResolver is null should throw NullPointerException")
    void constructor_whenOperationMetadataResolverIsNull_shouldThrowNullPointerException() {
        // when / then
        assertThatThrownBy(() -> new IdempotencyKeyArgumentResolver(null, keyExtractor))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("operationMetadataResolver cannot be null");
    }

    @Test
    @DisplayName("UT constructor when keyExtractor is null should throw NullPointerException")
    void constructor_whenKeyExtractorIsNull_shouldThrowNullPointerException() {
        // when / then
        assertThatThrownBy(() -> new IdempotencyKeyArgumentResolver(operationMetadataResolver, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("keyExtractor cannot be null");
    }

    @Test
    @DisplayName("UT supportsParameter() when the parameter carries @IdempotencyKey should return true")
    void supportsParameter_whenParameterCarriesIdempotencyKey_shouldReturnTrue() {
        // when
        boolean result = tested.supportsParameter(parameter(0));

        // then
        assertThat(result).isTrue();
    }

    @Test
    @DisplayName("UT supportsParameter() when the parameter is a plain UUID should return false")
    void supportsParameter_whenParameterIsPlainUuid_shouldReturnFalse() {
        // when
        boolean result = tested.supportsParameter(parameter(1));

        // then
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("UT resolveArgument() should return the key carried under the header name of the call site")
    void resolveArgument_shouldReturnKeyCarriedUnderHeaderNameOfCallSite() throws Exception {
        // given
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/payments");
        request.addHeader(HEADER_NAME, KEY.toString());
        ArgumentCaptor<RequestContext> requestContext = ArgumentCaptor.forClass(RequestContext.class);
        givenCallSiteReadsHeader();
        when(keyExtractor.extract(eq(HEADER_NAME), requestContext.capture())).thenReturn(KEY);

        // when
        Object result = tested.resolveArgument(parameter(0), null, new ServletWebRequest(request), null);

        // then
        assertThat(result).isEqualTo(KEY);
        assertThat(requestContext.getValue().getHeader(HEADER_NAME)).isEqualTo(KEY.toString());
    }

    @Test
    @DisplayName("UT resolveArgument() when there is no servlet request should throw IllegalStateException without reading a key")
    void resolveArgument_whenThereIsNoServletRequest_shouldThrowIllegalStateExceptionWithoutReadingKey() {
        // given
        NativeWebRequest webRequest = mock(NativeWebRequest.class);
        givenCallSiteReadsHeader();

        // when / then
        assertThatThrownBy(() -> tested.resolveArgument(parameter(0), null, webRequest, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("@IdempotencyKey requires a servlet request");
        verifyNoInteractions(keyExtractor);
    }

    private void givenCallSiteReadsHeader() {
        when(operationMetadataResolver.resolve(eq(payMethod()), any()))
                .thenReturn(TestOperationMetadata.builder().headerName(HEADER_NAME).build());
    }

    private static MethodParameter parameter(int index) {
        return new MethodParameter(payMethod(), index);
    }

    private static Method payMethod() {
        try {
            return PaymentController.class.getDeclaredMethod("pay", UUID.class, UUID.class);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    static class PaymentController {

        public void pay(@IdempotencyKey UUID idempotencyKey, UUID paymentId) { }
    }
}
