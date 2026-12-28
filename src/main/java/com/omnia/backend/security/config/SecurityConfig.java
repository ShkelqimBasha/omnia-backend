package com.omnia.backend.security.config;

import com.omnia.backend.config.CorsProperties;
import com.omnia.backend.security.filter.JwtAuthenticationFilter;
import com.omnia.backend.security.integration.IntegrationAuthentication;
import com.omnia.backend.security.integration.IntegrationTokenFilter;
import com.omnia.backend.security.handler.RestAccessDeniedHandler;
import com.omnia.backend.security.handler.RestAuthenticationEntryPoint;
import com.omnia.backend.security.service.CustomUserDetailsService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.time.Duration;
import java.util.List;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(CorsProperties.class)
public class SecurityConfig {

    private final JwtAuthenticationFilter
            jwtAuthenticationFilter;

    private final CustomUserDetailsService
            userDetailsService;

    private final CorsProperties corsProperties;
    private final IntegrationTokenFilter
            integrationTokenFilter;

    private final RestAuthenticationEntryPoint
            authenticationEntryPoint;

    private final RestAccessDeniedHandler
            accessDeniedHandler;

    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter,
            CustomUserDetailsService userDetailsService,
            CorsProperties corsProperties,
            RestAuthenticationEntryPoint
                    authenticationEntryPoint,
            RestAccessDeniedHandler accessDeniedHandler,
            IntegrationTokenFilter integrationTokenFilter
    ) {
        this.integrationTokenFilter =
                integrationTokenFilter;
        this.jwtAuthenticationFilter =
                jwtAuthenticationFilter;

        this.userDetailsService =
                userDetailsService;

        this.corsProperties =
                corsProperties;

        this.authenticationEntryPoint =
                authenticationEntryPoint;

        this.accessDeniedHandler =
                accessDeniedHandler;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http
    ) throws Exception {

        http
                .cors(cors ->
                        cors.configurationSource(
                                corsConfigurationSource()
                        )
                )

                .csrf(csrf -> csrf.disable())

                .sessionManagement(session ->
                        session.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        )
                )

                .exceptionHandling(exceptions ->
                        exceptions
                                .authenticationEntryPoint(
                                        authenticationEntryPoint
                                )
                                .accessDeniedHandler(
                                        accessDeniedHandler
                                )
                )

                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/paypal/webhook").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/pok/webhook").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/paypal/return").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/promotions/paypal/return").permitAll()
                        .requestMatchers(
                                "/api/auth/register",
                                "/api/auth/login",
                                "/api/auth/google",
                                "/api/auth/2fa/verify",
                                "/api/auth/refresh",
                                "/api/auth/logout",
                                "/api/auth/verify-email",
                                "/api/auth/resend-verification",
                                "/api/auth/forgot-password",
                                "/api/auth/reset-password",
                                "/api/auth/reset-password-link",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/v3/api-docs/**",
                                "/actuator/health",
                                "/actuator/health/**",
                                "/livez",
                                "/readyz"
                        )
                        .permitAll()

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/products",
                                "/api/products/**",
                                "/api/categories",
                                "/api/categories/**",
                                "/api/organizations/catalog",
                                // Exchange rates (units per 1 EUR) for showing prices in Lek.
                                "/api/rates",
                                // Follower count of a public shop; a signed-in caller
                                // also learns whether they follow it (ShopFollowController).
                                "/api/organizations/*/follow",
                                // Catalog media for guest buyers (web). FileUploadController
                                // only serves files of ACTIVE products/organizations to guests.
                                "/api/files/*",
                                "/api/product-images/product/*",
                                // Visible product reviews for guests (web). Hidden
                                // reviews are filtered by ReviewService.
                                "/api/reviews/product/*",
                                // Guest order options, and a guest order by its random reference.
                                "/api/guest-orders/*"
                        )
                        .permitAll()

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/products/*/view",
                                // One opened public page, sent by the web (VisitController). No personal data.
                                "/api/visits",
                                // Ordering without an account, and which payment ways a cart accepts.
                                "/api/guest-orders",
                                "/api/orders/checkout/payment-options"
                        )
                        .permitAll()

                        .requestMatchers(
                                "/api/roles/**"
                        )
                        .hasAnyRole(
                                "SUPER_ADMIN",
                                "ADMIN"
                        )

                        // The integration API: only a request authenticated with an integration
                        // token (IntegrationTokenFilter). A user's JWT does not open it.
                        .requestMatchers(
                                "/api/integrations/**"
                        )
                        .hasRole(
                                IntegrationAuthentication.ROLE
                        )

                        .anyRequest()
                        .authenticated()
                )

                .userDetailsService(
                        userDetailsService
                )

                .addFilterBefore(
                        integrationTokenFilter,
                        UsernamePasswordAuthenticationFilter.class
                )

                .addFilterBefore(
                        jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class
                )

                .httpBasic(httpBasic ->
                        httpBasic.disable()
                )

                .formLogin(form ->
                        form.disable()
                );

        return http.build();
    }

    @Bean
    public CorsConfigurationSource
    corsConfigurationSource() {

        CorsConfiguration configuration =
                new CorsConfiguration();

        configuration.setAllowedOrigins(
                corsProperties.allowedOrigins()
        );

        configuration.setAllowedMethods(
                List.of(
                        HttpMethod.GET.name(),
                        HttpMethod.POST.name(),
                        HttpMethod.PUT.name(),
                        HttpMethod.PATCH.name(),
                        HttpMethod.DELETE.name(),
                        HttpMethod.OPTIONS.name()
                )
        );

        configuration.setAllowedHeaders(
                List.of(
                        HttpHeaders.AUTHORIZATION,
                        HttpHeaders.CONTENT_TYPE,
                        HttpHeaders.ACCEPT,
                        "X-Correlation-ID",
                        // Client capabilities, e.g. "cart-reminder" (NotificationController).
                        "X-Omnia-Features"
                )
        );

        configuration.setExposedHeaders(
                List.of(
                        HttpHeaders.LOCATION,
                        "X-Correlation-ID"
                )
        );

        /*
         * Authentication uses Bearer tokens rather than
         * browser cookies.
         */
        configuration.setAllowCredentials(false);

        configuration.setMaxAge(
                Duration.ofHours(1)
        );

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration(
                "/**",
                configuration
        );

        return source;
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration configuration
    ) throws Exception {
        return configuration
                .getAuthenticationManager();
    }
}
