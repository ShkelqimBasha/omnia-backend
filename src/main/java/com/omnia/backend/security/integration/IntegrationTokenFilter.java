package com.omnia.backend.security.integration;

import com.omnia.backend.security.handler.SecurityErrorResponseWriter;
import com.omnia.backend.security.throttle.ClientIp;
import com.omnia.backend.security.throttle.RateLimiter;
import com.omnia.backend.service.impl.IntegrationTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;

/**
 * Authenticates /api/integrations/** with an integration token, and only those paths: a token sent
 * anywhere else is ignored here (and is not a valid JWT, so the request stays anonymous), and a
 * user's JWT does not open the integration API.
 */
@Component
public class IntegrationTokenFilter extends OncePerRequestFilter {

    public static final String PATH_PREFIX = "/api/integrations/";

    private static final String BEARER = "Bearer ";
    private static final Duration WINDOW = Duration.ofMinutes(1);
    /** Wrong tokens from one address: slows guessing without getting in a working client's way. */
    private static final int FAILURES_PER_MINUTE = 20;
    /** Requests of one token. */
    private static final int REQUESTS_PER_MINUTE = 600;

    private final IntegrationTokenService tokens;
    private final RateLimiter limiter;
    private final SecurityErrorResponseWriter errors;

    public IntegrationTokenFilter(IntegrationTokenService tokens, RateLimiter limiter,
                                  SecurityErrorResponseWriter errors) {
        this.tokens = tokens;
        this.limiter = limiter;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith(PATH_PREFIX);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String failures = "integration-fail:" + ClientIp.of(request);
        if (limiter.count(failures, WINDOW) >= FAILURES_PER_MINUTE) {
            tooMany(request, response, failures);
            return;
        }

        String header = request.getHeader("Authorization");
        String raw = header != null && header.startsWith(BEARER) ? header.substring(BEARER.length()).trim() : "";
        Optional<IntegrationPrincipal> principal = tokens.authenticate(raw);
        if (principal.isEmpty()) {
            // Never log or return the token that was sent.
            limiter.tryAcquire(failures, FAILURES_PER_MINUTE, WINDOW);
            SecurityContextHolder.clearContext();
            errors.write(request, response, HttpStatus.UNAUTHORIZED,
                    "A valid integration token is required");
            return;
        }

        String usage = "integration-token:" + principal.get().tokenId();
        if (!limiter.tryAcquire(usage, REQUESTS_PER_MINUTE, WINDOW)) {
            tooMany(request, response, usage);
            return;
        }

        SecurityContextHolder.getContext().setAuthentication(new IntegrationAuthentication(principal.get()));
        chain.doFilter(request, response);
    }

    private void tooMany(HttpServletRequest request, HttpServletResponse response, String key) throws IOException {
        long seconds = Math.max(1, limiter.millisUntilFree(key, WINDOW) / 1000);
        response.setHeader("Retry-After", String.valueOf(seconds));
        errors.write(request, response, HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Please try again later.");
    }
}
