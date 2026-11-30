package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * POK Payments (https://docs.pokpay.io): card, Apple Pay and Google Pay checkouts.
 *
 * <p>Off unless {@code omnia.pok.enabled=true}, {@code omnia.pok.environment} is exactly
 * "staging" or "production", and the credentials file declares the same environment and holds
 * {@code keyId}, {@code keySecret}, {@code merchantId} and {@code webhookSecret}. Any other
 * combination leaves the gateway not ready, so nothing is sent. The keys never leave this server.
 */
@Component
public class PokGateway {
    public static final String STAGING = "staging";
    public static final String PRODUCTION = "production";
    private static final String STAGING_API = "https://api-staging.pokpay.io";
    private static final String PRODUCTION_API = "https://api.pokpay.io";

    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Value("${omnia.pok.enabled:false}") private boolean enabled;
    @Value("${omnia.pok.environment:staging}") private String environment = STAGING;
    @Value("${omnia.pok.credentials-file:}") private String file = "";
    @Value("${omnia.pok.public-base:https://api.myomniaapp.com}") private String publicBase = "https://api.myomniaapp.com";
    /** Web page that finishes a card checkout, e.g. https://myomniaapp.com/pagesa/karte. */
    @Value("${omnia.pok.web-return-url:}") private String webReturnUrl = "";

    /** POK refused or failed a request; {@code status} is the HTTP status (0 = no response). */
    public static class Failure extends IllegalStateException {
        public final int status;
        public final String code;

        Failure(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    public PokGateway(ObjectMapper json) {
        this.json = json;
    }

    private JsonNode credentials() {
        try {
            return json.readTree(Files.readString(Path.of(file)));
        } catch (Exception ex) {
            throw new IllegalStateException("POK is not configured");
        }
    }

    String setting() {
        return STAGING.equals(environment) || PRODUCTION.equals(environment) ? environment : null;
    }

    public boolean ready() {
        String setting = setting();
        if (!enabled || setting == null || file == null || file.isBlank()) return false;
        if (publicBase == null || !publicBase.matches("https://[A-Za-z0-9.-]+(?::[0-9]+)?")) return false;
        try {
            JsonNode c = credentials();
            return setting.equals(c.path("environment").asText(""))
                    && !c.path("keyId").asText().isBlank()
                    && !c.path("keySecret").asText().isBlank()
                    && c.path("merchantId").asText().matches("[0-9a-fA-F-]{8,64}")
                    && !c.path("webhookSecret").asText().isBlank();
        } catch (Exception ex) {
            return false;
        }
    }

    public void requireReady() {
        if (!ready()) throw new IllegalStateException("POK is not configured");
    }

    /** "staging" or "production" when ready, else null. */
    public String environment() {
        return ready() ? setting() : null;
    }

    public String webReturnUrl() {
        return webReturnUrl == null || webReturnUrl.isBlank() ? null : webReturnUrl.replaceAll("/+$", "");
    }

    String webhookSecret() {
        requireReady();
        return credentials().path("webhookSecret").asText();
    }

    private String api() {
        return PRODUCTION.equals(setting()) ? PRODUCTION_API : STAGING_API;
    }

    private String merchant() {
        return credentials().path("merchantId").asText();
    }

    /** A fresh token per payment flow, as POK recommends (tokens last 8 hours, no refresh). */
    private String login() {
        JsonNode c = credentials();
        ObjectNode body = json.createObjectNode()
                .put("keyId", c.path("keyId").asText())
                .put("keySecret", c.path("keySecret").asText());
        String token = send("POST", "/auth/sdk/login", null, body).path("data").path("accessToken").asText("");
        if (token.isBlank()) throw new Failure(0, "", "POK login returned no token");
        return token;
    }

    /**
     * POST /merchants/{merchantId}/sdk-orders with auto-capture. Returns {@code data.sdkOrder}.
     * {@code checkoutId} is our reference; the buyer comes back to the web page with it.
     */
    public JsonNode createOrder(String checkoutId, BigDecimal amount, String currency, String description) {
        requireReady();
        ObjectNode body = json.createObjectNode();
        body.put("amount", amount);
        body.put("currencyCode", currency);
        body.put("autoCapture", true);
        body.put("description", description);
        body.put("merchantCustomReference", checkoutId);
        body.put("expiresAfterMinutes", 60);
        body.put("eventsWebhookUrl", publicBase + "/api/pok/webhook");
        String web = webReturnUrl();
        if (web != null) {
            body.put("redirectUrl", web + "/" + checkoutId);
            body.put("failRedirectUrl", web + "/" + checkoutId + "?failed=1");
        }
        return send("POST", "/merchants/" + merchant() + "/sdk-orders", login(), body).path("data").path("sdkOrder");
    }

    /** GET .../sdk-orders/{id}/status: the compact order with {@code status}, amounts and {@code can}. */
    public JsonNode status(String pokOrderId) {
        requireReady();
        return send("GET", "/merchants/" + merchant() + "/sdk-orders/" + pokOrderId + "/status", login(), null)
                .path("data").path("sdkOrder");
    }

    /** Closes an unpaid order so it can no longer be paid. */
    public void cancel(String pokOrderId, String reason) {
        requireReady();
        send("POST", "/merchants/" + merchant() + "/sdk-orders/" + pokOrderId + "/cancel", login(),
                json.createObjectNode().put("cancellationReason", reason));
    }

    /** Full refund when {@code amount} is null. */
    public void refund(String pokOrderId, BigDecimal amount, String reason) {
        requireReady();
        ObjectNode body = json.createObjectNode().put("refundReason", reason);
        if (amount != null) body.put("refundAmount", amount);
        send("POST", "/merchants/" + merchant() + "/sdk-orders/" + pokOrderId + "/refund", login(), body);
    }

    private JsonNode send(String method, String path, String token, JsonNode body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(api() + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json");
            if (token != null) request.header("Authorization", "Bearer " + token);
            if (body != null) {
                request.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8));
            } else {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode parsed = response.body() == null || response.body().isBlank()
                    ? json.createObjectNode() : json.readTree(response.body());
            if (response.statusCode() / 100 != 2) {
                throw new Failure(response.statusCode(), parsed.path("serverStatusCode").asText(""),
                        "POK " + method + " " + path.replaceAll("/merchants/[^/]+", "/merchants/…")
                                + " failed: " + response.statusCode() + " " + parsed.path("message").asText(""));
            }
            return parsed;
        } catch (Failure failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure(0, "", "POK request interrupted");
        } catch (Exception ex) {
            throw new Failure(0, "", "POK unreachable: " + ex.getClass().getSimpleName());
        }
    }
}
