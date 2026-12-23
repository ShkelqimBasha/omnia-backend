package com.omnia.backend.security.throttle;

import com.omnia.backend.security.handler.SecurityErrorResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/**
 * Per-IP limits on the sign-in, sign-up, 2FA, password, coupon, view-tracking and
 * SEO facet endpoints. Auth limits are generous because the website server signs users
 * in from one IP when proxied; per-account lockouts in {@link LoginAttempts} and
 * {@code TwoFactorService} are the main brute-force guards.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthThrottleFilter extends OncePerRequestFilter {

    record Rule(String name, int limit, Duration window) {
    }

    static final Rule LOGIN = new Rule("login", 60, Duration.ofMinutes(1));
    static final Rule REGISTER = new Rule("register", 40, Duration.ofMinutes(10));
    static final Rule PASSWORD = new Rule("password", 30, Duration.ofMinutes(10));
    static final Rule REFRESH = new Rule("refresh", 300, Duration.ofMinutes(1));
    static final Rule COUPON = new Rule("coupon", 60, Duration.ofMinutes(1));
    // The website reports every visitor's views from its own server, so this counts them all together.
    static final Rule PRODUCT_VIEW = new Rule("product-view", 600, Duration.ofMinutes(1));
    // Tries, not orders: GuestCheckoutService limits the orders themselves.
    static final Rule GUEST_ORDER = new Rule("guest-order", 30, Duration.ofMinutes(10));
    static final Rule GUEST_READ = new Rule("guest-read", 120, Duration.ofMinutes(1));
    static final Rule SEO_FACETS = new Rule("seo-facets", 120, Duration.ofMinutes(1));

    private static final String COUPON_PREFIX = "/api/coupons/";
    private static final String PRODUCTS_PREFIX = "/api/products/";
    private static final String VIEW_SUFFIX = "/view";

    private final RateLimiter limiter;
    private final SecurityErrorResponseWriter errors;

    public AuthThrottleFilter(RateLimiter limiter, SecurityErrorResponseWriter errors) {
        this.limiter = limiter;
        this.errors = errors;
    }

    static Rule ruleFor(String method, String path) {
        if (path == null) return null;
        if ("POST".equals(method)) {
            Rule exact = switch (path) {
                case "/api/auth/login", "/api/auth/google", "/api/auth/2fa/verify",
                     "/api/auth/2fa/enable", "/api/auth/2fa/disable",
                     "/api/auth/2fa/recovery-codes" -> LOGIN;
                case "/api/auth/register" -> REGISTER;
                case "/api/auth/forgot-password", "/api/auth/resend-verification",
                     "/api/auth/reset-password" -> PASSWORD;
                case "/api/auth/refresh" -> REFRESH;
                case "/api/guest-orders" -> GUEST_ORDER;
                default -> null;
            };
            if (exact != null) return exact;
            if (isProductViewPath(path)) return PRODUCT_VIEW;
            return null;
        }
        if ("GET".equals(method)) {
            if ("/api/products/seo-facets".equals(path)) return SEO_FACETS;
            if (path.startsWith("/api/guest-orders/") && !path.endsWith("/options")) return GUEST_READ;
            if (path.startsWith(COUPON_PREFIX)
                    && path.length() > COUPON_PREFIX.length()
                    && path.indexOf('/', COUPON_PREFIX.length()) < 0) {
                return COUPON;
            }
        }
        return null;
    }

    private static boolean isProductViewPath(String path) {
        if (!path.startsWith(PRODUCTS_PREFIX) || !path.endsWith(VIEW_SUFFIX)) return false;
        int start = PRODUCTS_PREFIX.length();
        int end = path.length() - VIEW_SUFFIX.length();
        if (end <= start) return false;
        for (int i = start; i < end; i++) {
            char c = path.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Rule rule = ruleFor(request.getMethod(), request.getRequestURI());
        if (rule != null) {
            String key = "ip:" + rule.name() + ":" + ClientIp.of(request);
            if (!limiter.tryAcquire(key, rule.limit(), rule.window())) {
                long seconds = Math.max(1, limiter.millisUntilFree(key, rule.window()) / 1000);
                response.setHeader("Retry-After", String.valueOf(seconds));
                errors.write(request, response, HttpStatus.TOO_MANY_REQUESTS,
                        "Too many requests. Please try again later.");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
