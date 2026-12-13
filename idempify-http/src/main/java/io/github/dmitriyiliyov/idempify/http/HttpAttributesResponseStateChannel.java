package io.github.dmitriyiliyov.idempify.http;

import io.github.dmitriyiliyov.idempify.core.response.ResponseState;
import io.github.dmitriyiliyov.idempify.core.response.ResponseStateChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

public class HttpAttributesResponseStateChannel implements ResponseStateChannel {

    private static final Logger log = LoggerFactory.getLogger(HttpAttributesResponseStateChannel.class);
    private static final String ATTRIBUTE_NAME =
            HttpAttributesResponseStateChannel.class.getName() + ".IDEMPOTENT_OPERATION_RESPONSE_STATE";

    @Override
    public void publish(ResponseState state) {
        getRequestAttributes().setAttribute(ATTRIBUTE_NAME, state, RequestAttributes.SCOPE_REQUEST);
    }

    @Override
    public ResponseState consume() {
        RequestAttributes attributes = getRequestAttributes();
        ResponseState state = (ResponseState) attributes.getAttribute(ATTRIBUTE_NAME, RequestAttributes.SCOPE_REQUEST);
        attributes.removeAttribute(ATTRIBUTE_NAME, RequestAttributes.SCOPE_REQUEST);
        return state;
    }

    private RequestAttributes getRequestAttributes() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            log.warn("""
                    No HTTP request is bound to the current thread, so there is nowhere to keep the response state; \
                    this channel only works on the thread that serves the request""");
            throw new IllegalStateException("No HTTP request is bound to the current thread");
        }
        return attributes;
    }
}
