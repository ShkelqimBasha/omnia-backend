package com.omnia.backend.delivery;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/** Pure delivery rules (unit tested in CourierRulesTest). Messages are shown to people: Albanian. */
public final class CourierRules {

    public static final String ASSIGNED = "ASSIGNED";
    public static final String PICKED_UP = "PICKED_UP";
    public static final String ON_THE_WAY = "ON_THE_WAY";
    public static final String DELIVERED = "DELIVERED";
    public static final String FAILED = "FAILED";
    /** After a failed delivery the parcel went back to the shop: the order is cancelled and its stock returns. */
    public static final String RETURNED = "RETURNED";

    /** What the courier may mark next. */
    private static final Map<String, Set<String>> NEXT = Map.of(
            ASSIGNED, Set.of(PICKED_UP),
            PICKED_UP, Set.of(ON_THE_WAY, DELIVERED, FAILED),
            ON_THE_WAY, Set.of(DELIVERED, FAILED),
            FAILED, Set.of(ON_THE_WAY, DELIVERED, RETURNED),
            DELIVERED, Set.of(),
            RETURNED, Set.of());

    /** Order statuses a courier can be assigned to: confirmed by the shop and not yet delivered. */
    public static final Set<String> ASSIGNABLE_ORDER = Set.of("CONFIRMED", "PROCESSING", "SHIPPED");

    private CourierRules() {
    }

    public static boolean canMove(String from, String to) {
        return NEXT.getOrDefault(from, Set.of()).contains(to);
    }

    /** A courier still has the parcel: they cannot be removed and the delivery cannot be taken away. */
    public static boolean carrying(String status) {
        return PICKED_UP.equals(status) || ON_THE_WAY.equals(status) || FAILED.equals(status);
    }

    /** Reason for a failed delivery: required, trimmed, at most 300 characters. */
    public static String failureReason(String raw) {
        String reason = raw == null ? "" : raw.replaceAll("\s+", " ").trim();
        if (reason.isEmpty()) throw new IllegalArgumentException("Shkruaj pse nuk u dorëzua porosia.");
        return reason.length() > 300 ? reason.substring(0, 300) : reason;
    }

    /** Cash the courier says they collected: required for unpaid cash-on-delivery, 0..99999999.99. */
    public static BigDecimal cash(BigDecimal amount, boolean cashOnDelivery) {
        if (!cashOnDelivery) return null;
        if (amount == null) throw new IllegalArgumentException("Shkruaj shumën që more në dorë.");
        if (amount.signum() < 0 || amount.scale() > 2 || amount.compareTo(new BigDecimal("99999999.99")) > 0)
            throw new IllegalArgumentException("Shuma e marrë nuk është e vlefshme.");
        return amount;
    }
}
