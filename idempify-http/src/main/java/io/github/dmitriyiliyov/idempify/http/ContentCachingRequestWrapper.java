package io.github.dmitriyiliyov.idempify.http;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class ContentCachingRequestWrapper extends HttpServletRequestWrapper {

    private static final Logger log = LoggerFactory.getLogger(ContentCachingRequestWrapper.class);
    private final byte [] body;
    private Map<String, String[]> parameters;

    public ContentCachingRequestWrapper(HttpServletRequest request) {
        super(request);
        try {
            body = request.getInputStream().readAllBytes();
        } catch (IOException e) {
            log.error("Error when reading request body", e);
            throw new RuntimeException("Error when reading request body", e);
        }
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        ByteArrayInputStream stream = new ByteArrayInputStream(body);
        return new ServletInputStream() {

            @Override
            public int read() {
                return stream.read();
            }

            @Override
            public boolean isFinished() {
                return stream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {}
        };
    }

    @Override
    public BufferedReader getReader() throws IOException {
        return new BufferedReader(new InputStreamReader(getInputStream(), charset()));
    }

    @Override
    public String getParameter(String name) {
        String value = super.getParameter(name);
        if (value != null || !isFormPost()) {
            return value;
        }
        String [] values = getParameterMap().get(name);
        return values == null ? null : values[0];
    }

    @Override
    public String [] getParameterValues(String name) {
        return isFormPost() ? getParameterMap().get(name) : super.getParameterValues(name);
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return isFormPost() ? Collections.enumeration(getParameterMap().keySet()) : super.getParameterNames();
    }

    /**
     * The parameters of the original request together with those of a form body. The container reads the latter
     * from the stream drained in the constructor, so it finds none and they are parsed from the cached body.
     */
    @Override
    public Map<String, String[]> getParameterMap() {
        if (!isFormPost()) {
            return super.getParameterMap();
        }
        if (parameters == null) {
            parameters = Collections.unmodifiableMap(mergeFormParameters());
        }
        return parameters;
    }

    private boolean isFormPost() {
        String contentType = getContentType();
        return body.length > 0
                && "POST".equals(getMethod())
                && contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    }

    /**
     * Values of the query string come before those of the body, as the servlet specification orders them. A
     * parameter the original request knows although the query string does not carry it was already read from the
     * body, so its values are not added twice.
     */
    private Map<String, String[]> mergeFormParameters() {
        Map<String, String[]> merged = new LinkedHashMap<>(super.getParameterMap());
        Set<String> queryNames = parse(getQueryString()).keySet();
        parse(new String(body, charset())).forEach((name, values) -> {
            String [] formValues = values.toArray(String[]::new);
            if (!merged.containsKey(name)) {
                merged.put(name, formValues);
            } else if (queryNames.contains(name)) {
                merged.merge(name, formValues, StringUtils::concatenateStringArrays);
            }
        });
        return merged;
    }

    private Map<String, List<String>> parse(String encoded) {
        Map<String, List<String>> parsed = new LinkedHashMap<>();
        for (String pair : StringUtils.tokenizeToStringArray(encoded, "&", false, true)) {
            int separator = pair.indexOf('=');
            String encodedName = separator < 0 ? pair : pair.substring(0, separator);
            String encodedValue = separator < 0 ? "" : pair.substring(separator + 1);
            try {
                String name = URLDecoder.decode(encodedName, charset());
                String value = URLDecoder.decode(encodedValue, charset());
                if (!name.isEmpty()) {
                    parsed.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
                }
            } catch (IllegalArgumentException e) {
                log.debug("Request parameter '{}' is not decodable, leaving it out", encodedName);
            }
        }
        return parsed;
    }

    private Charset charset() {
        String encoding = getCharacterEncoding();
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding);
        } catch (IllegalArgumentException e) {
            log.warn("Request declares an unusable character encoding '{}', reading its body as UTF-8", encoding);
            return StandardCharsets.UTF_8;
        }
    }
}
