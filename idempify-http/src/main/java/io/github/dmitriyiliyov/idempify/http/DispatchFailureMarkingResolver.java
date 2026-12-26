package io.github.dmitriyiliyov.idempify.http;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Marks a request in which an exception reached the exception resolvers of {@code DispatcherServlet} with the class
 * name of that exception, whichever resolver answers it afterwards. An {@link Error} the servlet wrapped into a
 * {@code ServletException} is named itself, as it is on the record of an operation that failed with it. It answers nothing itself - {@code null} lets resolution go on - and comes
 * first, so that no resolver can answer before the mark is set.
 * <p>
 * The servlet's own traces are not enough: {@code DispatcherServlet.EXCEPTION_ATTRIBUTE} is set only when the
 * resolver wrote the body itself, and the {@code jakarta.servlet.error.*} attributes of a resolution into a view
 * are cleared as soon as that view is rendered.
 */
final class DispatchFailureMarkingResolver implements HandlerExceptionResolver, Ordered {

    private static final String DISPATCH_FAILED_ATTRIBUTE = DispatchFailureMarkingResolver.class.getName() + ".FAILED";

    @Nullable
    @Override
    public ModelAndView resolveException(@NonNull HttpServletRequest request,
                                         @NonNull HttpServletResponse response,
                                         @Nullable Object handler,
                                         @NonNull Exception ex) {
        request.setAttribute(DISPATCH_FAILED_ATTRIBUTE, nameOf(ex));
        return null;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * The class name of the failure the resolvers were given, or {@code null} if none reached them. Falls back to
     * {@link DispatcherServlet#EXCEPTION_ATTRIBUTE} for a resolver of the application that is ordered as high and
     * answered before the mark was set.
     */
    public static String getAndClearAttribute(HttpServletRequest request) {
        String attribute = (String) request.getAttribute(DISPATCH_FAILED_ATTRIBUTE);
        if (attribute == null) {
            Exception exposed = (Exception) request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE);
            return exposed == null ? null : nameOf(exposed);
        }
        request.removeAttribute(DISPATCH_FAILED_ATTRIBUTE);
        return attribute;
    }

    private static String nameOf(Exception ex) {
        Throwable failure = ex instanceof ServletException && ex.getCause() instanceof Error ? ex.getCause() : ex;
        return failure.getClass().getName();
    }
}
