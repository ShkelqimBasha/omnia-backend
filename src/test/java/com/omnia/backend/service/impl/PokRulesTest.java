package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PokRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SECRET = "whsec_test";
    private static final String BODY = "{\"id\":\"e1\",\"type\":\"order.paid\"}";
    private static final String ORDER = "3f1c2a9e-7b4d-4c1e-9a55-2d8e6f0b7c11";
    private static final String CHECKOUT = "11111111-2222-3333-4444-555555555555";

    private static String header(long t, String secret, String body) {
        return "t=" + t + ",v1=" + PokRules.hmac(secret, t + "." + body);
    }

    @Test
    void signatureMatchesTheRawBodyAndTime() {
        long now = 1_757_000_000L;
        assertTrue(PokRules.signatureValid(BODY, header(now, SECRET, BODY), SECRET, now));
        // Any of several v1 values (secret rotation).
        assertTrue(PokRules.signatureValid(BODY, "t=" + now + ",v1=" + "0".repeat(64) + ",v1="
                + PokRules.hmac(SECRET, now + "." + BODY), SECRET, now));
    }

    @Test
    void signatureRejectsTamperingWrongSecretOldEventsAndJunk() {
        long now = 1_757_000_000L;
        assertFalse(PokRules.signatureValid(BODY + " ", header(now, SECRET, BODY), SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, header(now, "other", BODY), SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, header(now - 301, SECRET, BODY), SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, "v1=" + PokRules.hmac(SECRET, now + "." + BODY), SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, "t=abc,v1=00", SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, null, SECRET, now));
        assertFalse(PokRules.signatureValid(BODY, header(now, SECRET, BODY), "", now));
    }

    private static JsonNode order(String status, String amount, String currency, String reference, String captured) throws Exception {
        return JSON.readTree("{\"id\":\"" + ORDER + "\",\"status\":\"" + status + "\",\"amount\":" + amount
                + ",\"finalAmount\":" + amount + ",\"currencyCode\":\"" + currency + "\",\"merchantCustomReference\":\""
                + reference + "\",\"capturedAmount\":" + captured + ",\"refundableAmount\":" + captured + "}");
    }

    @Test
    void outcomeFollowsStatusWhenEverythingMatches() throws Exception {
        BigDecimal amount = new BigDecimal("39.50");
        assertEquals(PokRules.Outcome.UNPAID, PokRules.outcome(order("created", "39.5", "EUR", CHECKOUT, "0"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.PAID, PokRules.outcome(order("paid", "39.50", "EUR", CHECKOUT, "39.5"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.CLOSED, PokRules.outcome(order("expired", "39.5", "EUR", CHECKOUT, "0"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.CLOSED, PokRules.outcome(order("canceled", "39.5", "EUR", CHECKOUT, "0"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.REFUNDED, PokRules.outcome(order("refunded", "39.5", "EUR", CHECKOUT, "39.5"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.PARTIALLY_REFUNDED, PokRules.outcome(order("partially_refunded", "39.5", "EUR", CHECKOUT, "39.5"), ORDER, CHECKOUT, amount, "EUR"));
    }

    @Test
    void anythingThatDoesNotMatchNeedsAPerson() throws Exception {
        BigDecimal amount = new BigDecimal("39.50");
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("paid", "1", "EUR", CHECKOUT, "1"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("paid", "39.5", "ALL", CHECKOUT, "39.5"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("paid", "39.5", "EUR", "someone-else", "39.5"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("paid", "39.5", "EUR", CHECKOUT, "39.5"), "other-order", CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("awaiting_capture", "39.5", "EUR", CHECKOUT, "0"), ORDER, CHECKOUT, amount, "EUR"));
        // Canceled after money was captured is not a clean "unpaid".
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(order("canceled", "39.5", "EUR", CHECKOUT, "39.5"), ORDER, CHECKOUT, amount, "EUR"));
        assertEquals(PokRules.Outcome.MISMATCH, PokRules.outcome(JSON.missingNode(), ORDER, CHECKOUT, amount, "EUR"));
    }

    @Test
    void refundedAmountAndCardDigits() throws Exception {
        JsonNode partial = JSON.readTree("{\"capturedAmount\":40,\"refundableAmount\":15.5}");
        assertEquals(0, new BigDecimal("24.5").compareTo(PokRules.refunded(partial)));
        assertNull(PokRules.refunded(JSON.readTree("{\"capturedAmount\":40}")));
        assertEquals("1111", PokRules.last4("**** 1111"));
        assertNull(PokRules.last4("**"));
        assertNull(PokRules.last4(null));
    }
}
