package com.omnia.backend.security.device;

import com.omnia.backend.dto.response.AuthResponse;
import com.omnia.backend.security.jwt.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Set;

/**
 * After a sign-in answered with tokens (password, Google, or the 2FA code), records the device.
 * Refreshes are not sign-ins and are ignored.
 */
@ControllerAdvice
public class LoginDeviceAdvice implements ResponseBodyAdvice<Object> {

    private static final Logger log = LoggerFactory.getLogger(LoginDeviceAdvice.class);
    private static final Set<String> SIGN_IN_PATHS =
            Set.of("/api/auth/login", "/api/auth/google", "/api/auth/2fa/verify");

    private final LoginDevices devices;
    private final JwtService jwt;

    public LoginDeviceAdvice(LoginDevices devices, JwtService jwt) {
        this.devices = devices;
        this.jwt = jwt;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof AuthResponse auth && auth.getAccessToken() != null
                && SIGN_IN_PATHS.contains(request.getURI().getPath())) {
            try {
                devices.seen(jwt.extractUsername(auth.getAccessToken()),
                        request.getHeaders().getFirst("X-Omnia-Device"),
                        firstNonBlank(request.getHeaders().getFirst("X-Omnia-Device-Name"),
                                request.getHeaders().getFirst("User-Agent")));
            } catch (RuntimeException neverBlockSignIn) {
                log.warn("Login device not recorded: {}", neverBlockSignIn.getClass().getSimpleName());
            }
        }
        return body;
    }

    private static String firstNonBlank(String a, String b) {
        String value = a != null && !a.isBlank() ? a : b;
        return value == null ? "" : value.length() > 300 ? value.substring(0, 300) : value;
    }
}
