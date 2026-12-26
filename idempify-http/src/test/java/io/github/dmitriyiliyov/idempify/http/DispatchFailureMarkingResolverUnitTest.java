package io.github.dmitriyiliyov.idempify.http;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.ModelAndView;

import static org.assertj.core.api.Assertions.assertThat;

class DispatchFailureMarkingResolverUnitTest {

    private final DispatchFailureMarkingResolver tested = new DispatchFailureMarkingResolver();
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/payments");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    @DisplayName("UT resolveException() when an exception reaches it should mark the request with its class and leave resolution to others")
    void resolveException_whenExceptionReachesIt_shouldMarkRequestWithItsClassAndLeaveResolutionToOthers() {
        // when
        ModelAndView result = tested.resolveException(request, response, null, new IllegalStateException("boom"));

        // then
        assertThat(result).isNull();
        assertThat(DispatchFailureMarkingResolver.getAndClearAttribute(request))
                .isEqualTo(IllegalStateException.class.getName());
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    @DisplayName("UT resolveException() when the servlet wrapped an Error should mark the request with the class of that Error")
    void resolveException_whenServletWrappedError_shouldMarkRequestWithClassOfThatError() {
        // when
        tested.resolveException(request, response, null, wrapped(new AssertionError("boom")));

        // then
        assertThat(DispatchFailureMarkingResolver.getAndClearAttribute(request))
                .isEqualTo(AssertionError.class.getName());
    }

    @Test
    @DisplayName("UT resolveException() when a ServletException carries an ordinary exception should mark the request with its own class")
    void resolveException_whenServletExceptionCarriesOrdinaryException_shouldMarkRequestWithItsOwnClass() {
        // when
        tested.resolveException(request, response, null, wrapped(new IllegalStateException("boom")));

        // then
        assertThat(DispatchFailureMarkingResolver.getAndClearAttribute(request))
                .isEqualTo(ServletException.class.getName());
    }

    @Test
    @DisplayName("UT getOrder() should put it before every other resolver")
    void getOrder_shouldPutItBeforeEveryOtherResolver() {
        // when / then
        assertThat(tested.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }

    @Test
    @DisplayName("UT getAndClearAttribute() when the request is marked should remove the mark")
    void getAndClearAttribute_whenRequestIsMarked_shouldRemoveMark() {
        // given
        tested.resolveException(request, response, null, new IllegalStateException("boom"));
        DispatchFailureMarkingResolver.getAndClearAttribute(request);

        // when
        String result = DispatchFailureMarkingResolver.getAndClearAttribute(request);

        // then
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("UT getAndClearAttribute() when the request is unmarked should answer null")
    void getAndClearAttribute_whenRequestIsUnmarked_shouldAnswerNull() {
        // when
        String result = DispatchFailureMarkingResolver.getAndClearAttribute(request);

        // then
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("UT getAndClearAttribute() when another resolver answered before the mark should name the failure the servlet exposed")
    void getAndClearAttribute_whenAnotherResolverAnsweredBeforeMark_shouldNameFailureServletExposed() {
        // given
        request.setAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE, new IllegalStateException("boom"));

        // when
        String result = DispatchFailureMarkingResolver.getAndClearAttribute(request);

        // then
        assertThat(result).isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    @DisplayName("UT getAndClearAttribute() when the failure the servlet exposed wraps an Error should name that Error")
    void getAndClearAttribute_whenFailureServletExposedWrapsError_shouldNameThatError() {
        // given
        request.setAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE, wrapped(new AssertionError("boom")));

        // when
        String result = DispatchFailureMarkingResolver.getAndClearAttribute(request);

        // then
        assertThat(result).isEqualTo(AssertionError.class.getName());
    }

    /**
     * The shape in which {@code DispatcherServlet} hands its resolvers a throwable the handler failed with.
     */
    private static ServletException wrapped(Throwable cause) {
        return new ServletException("Handler dispatch failed", cause);
    }
}
