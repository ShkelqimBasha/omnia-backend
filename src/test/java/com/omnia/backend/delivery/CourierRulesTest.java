package com.omnia.backend.delivery;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourierRulesTest {

    @Test
    void stepsFollowTheDelivery() {
        assertTrue(CourierRules.canMove("ASSIGNED", "PICKED_UP"));
        assertFalse(CourierRules.canMove("ASSIGNED", "DELIVERED"), "pick it up first");
        assertTrue(CourierRules.canMove("PICKED_UP", "DELIVERED"));
        assertTrue(CourierRules.canMove("ON_THE_WAY", "FAILED"));
        assertTrue(CourierRules.canMove("FAILED", "ON_THE_WAY"), "try again");
        assertTrue(CourierRules.canMove("FAILED", "RETURNED"), "or bring it back to the shop");
        assertFalse(CourierRules.canMove("ON_THE_WAY", "RETURNED"), "only after a failed delivery");
        assertFalse(CourierRules.canMove("RETURNED", "ON_THE_WAY"), "a returned parcel is closed");
        assertFalse(CourierRules.carrying("RETURNED"));
        assertFalse(CourierRules.canMove("DELIVERED", "FAILED"));
        assertFalse(CourierRules.canMove("ASSIGNED", "nonsense"));
    }

    @Test
    void carryingMeansTheCourierHasTheParcel() {
        assertFalse(CourierRules.carrying("ASSIGNED"));
        assertTrue(CourierRules.carrying("PICKED_UP"));
        assertTrue(CourierRules.carrying("FAILED"));
        assertFalse(CourierRules.carrying("DELIVERED"));
    }

    @Test
    void failedNeedsAReasonAndCashOnDeliveryNeedsTheAmount() {
        assertThrows(IllegalArgumentException.class, () -> CourierRules.failureReason("  "));
        assertEquals("Nuk ishte në shtëpi", CourierRules.failureReason("  Nuk ishte   në shtëpi "));
        assertEquals(300, CourierRules.failureReason("x".repeat(400)).length());
        assertNull(CourierRules.cash(null, false), "paid online: nothing to collect");
        assertThrows(IllegalArgumentException.class, () -> CourierRules.cash(null, true));
        assertThrows(IllegalArgumentException.class, () -> CourierRules.cash(new BigDecimal("-1"), true));
        assertThrows(IllegalArgumentException.class, () -> CourierRules.cash(new BigDecimal("1.234"), true));
        assertEquals(new BigDecimal("39.50"), CourierRules.cash(new BigDecimal("39.50"), true));
    }
}
