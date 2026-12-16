package com.omnia.backend.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * What the calling client knows how to show, sent in the header {@code X-Omnia-Features} as a
 * comma-separated list of tokens (e.g. {@code cart-reminder, price-on-request}). A client that
 * sends nothing (the released Android app) knows none of them.
 */
public final class ClientFeatures {

    public static final String HEADER = "X-Omnia-Features";

    private ClientFeatures() {
    }

    /** True when the list names the token: case-insensitive, spaces around a token ignored, whole tokens only. */
    public static boolean has(String features, String token) {
        if (features == null || token == null) return false;
        for (String part : features.split(",")) {
            if (part.trim().equalsIgnoreCase(token)) return true;
        }
        return false;
    }

    /** The same for the request being served; false outside a request (jobs, unit tests). */
    public static boolean currentRequestHas(String token) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) return false;
        HttpServletRequest request = servlet.getRequest();
        java.util.Enumeration<String> values = request.getHeaders(HEADER);
        while (values != null && values.hasMoreElements()) {
            if (has(values.nextElement(), token)) return true;
        }
        return false;
    }
}
