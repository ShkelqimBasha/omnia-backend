package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Pure rules for POK checkouts (unit tested in PokRulesTest). */
public final class PokRules {

    /** POK rejects nothing older, but we accept events only within 5 minutes of our clock. */
    static final long MAX_SKEW_SECONDS = 300;

    private PokRules() {
    }

    /**
     * {@code X-RPay-Signature: t=<unix seconds>,v1=<hex>[,v1=<hex>]}: v1 is HMAC-SHA256 of
     * {@code "<t>.<raw body>"} keyed with the signing secret. Any matching v1 is accepted (secret
     * rotation sends two). The raw bytes must be used, never a re-serialised body.
     */
    public static boolean signatureValid(String rawBody, String header, String secret, long nowSeconds) {
        if (rawBody == null || header == null || secret == null || secret.isBlank()) return false;
        Long timestamp = null;
        List<String> provided = new ArrayList<>();
        for (String part : header.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                } catch (NumberFormatException ignored) {
                    return false;
                }
            } else if ("v1".equals(key) && value.matches("[0-9a-fA-F]{64}")) {
                provided.add(value.toLowerCase());
            }
        }
        if (timestamp == null || provided.isEmpty()) return false;
        if (Math.abs(nowSeconds - timestamp) > MAX_SKEW_SECONDS) return false;
        byte[] expected = hmac(secret, timestamp + "." + rawBody).getBytes(StandardCharsets.US_ASCII);
        for (String candidate : provided) {
            if (MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.US_ASCII))) return true;
        }
        return false;
    }

    static String hmac(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC unavailable", ex);
        }
    }

    /** What a verified POK order status means for our checkout. */
    public enum Outcome {
        /** Not paid yet ({@code created}); the buyer may still pay. */
        UNPAID,
        /** Can no longer be paid ({@code expired} or {@code canceled}) and nothing was captured. */
        CLOSED,
        PAID,
        REFUNDED,
        PARTIALLY_REFUNDED,
        /** The order does not match this checkout (amount, currency or reference): a person must look. */
        MISMATCH
    }

    /**
     * Reads POK's order (from {@code /status} or a webhook's {@code data.order}) against what we
     * expect. Amount, currency and our reference must all match, or the answer is MISMATCH.
     */
    public static Outcome outcome(JsonNode order, String pokOrderId, String checkoutId, BigDecimal amount, String currency) {
        if (order == null || order.isMissingNode()) return Outcome.MISMATCH;
        if (!pokOrderId.equalsIgnoreCase(order.path("id").asText(""))) return Outcome.MISMATCH;
        String reference = order.path("merchantCustomReference").asText("");
        if (!reference.isEmpty() && !reference.equals(checkoutId)) return Outcome.MISMATCH;
        if (!currency.equals(order.path("currencyCode").asText(""))) return Outcome.MISMATCH;
        BigDecimal total = decimal(order.path("finalAmount"));
        if (total == null) total = decimal(order.path("amount"));
        if (total == null || total.compareTo(amount) != 0) return Outcome.MISMATCH;
        return switch (order.path("status").asText("")) {
            case "created" -> Outcome.UNPAID;
            case "expired", "canceled" -> {
                BigDecimal captured = decimal(order.path("capturedAmount"));
                yield captured == null || captured.signum() == 0 ? Outcome.CLOSED : Outcome.MISMATCH;
            }
            case "paid" -> Outcome.PAID;
            case "refunded" -> Outcome.REFUNDED;
            case "partially_refunded" -> Outcome.PARTIALLY_REFUNDED;
            // awaiting_capture never happens with autoCapture=true; anything new needs a person.
            default -> Outcome.MISMATCH;
        };
    }

    /** How much was refunded so far: captured − still refundable; null when POK did not say. */
    public static BigDecimal refunded(JsonNode order) {
        BigDecimal captured = decimal(order.path("capturedAmount"));
        BigDecimal refundable = decimal(order.path("refundableAmount"));
        if (captured == null || refundable == null) return null;
        BigDecimal value = captured.subtract(refundable);
        return value.signum() < 0 ? null : value;
    }

    /** "**** 1111" → "1111". */
    public static String last4(String hiddenNumber) {
        if (hiddenNumber == null) return null;
        String digits = hiddenNumber.replaceAll("[^0-9]", "");
        return digits.length() >= 4 ? digits.substring(digits.length() - 4) : null;
    }

    static BigDecimal decimal(JsonNode node) {
        if (node == null || !node.isNumber() && !node.isTextual()) return null;
        try {
            return new BigDecimal(node.asText());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
