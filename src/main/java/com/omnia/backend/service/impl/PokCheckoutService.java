package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.enums.PaymentMethod;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.service.interfaces.CheckoutService;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Card, Apple Pay and Google Pay checkouts through POK.
 *
 * <ol>
 *   <li>{@link #create}: reserves the cart like every checkout (orders PENDING, stock taken), marks the
 *       payments CARD and creates an auto-capture POK order for the exact total.</li>
 *   <li>The buyer pays in POK's form on the web page. A browser callback is never proof of payment.</li>
 *   <li>{@link #sync} (after the form, on the return page) and the signed {@link #webhook} read the order
 *       from POK and settle it: PAID marks the payments SUCCESS; refunds mark them and record what
 *       sellers already paid out owe back.</li>
 *   <li>{@link #abandon}: an unpaid checkout is closed at POK first, then its orders are cancelled and the
 *       stock is restored. A checkout POK says is paid is never cancelled here.</li>
 * </ol>
 * Unlike PayPal, an unpaid POK order moves no money, so a lost create response only leaves an
 * unpaid order at POK that expires by itself (60 minutes).
 */
@Service
public class PokCheckoutService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PokCheckoutService.class);
    static final String CURRENCY = "EUR";
    /** States that are final for the buyer: nothing more to pay or cancel. */
    static final Set<String> CLOSED = Set.of("PAID", "ABANDONED", "REFUNDED", "REVIEW");

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final CheckoutService checkout;
    private final PayPalRecoveryTransitions transitions;
    private final PokGateway gateway;
    private final ObjectMapper json;
    private final EntityManager em;
    private final TransactionTemplate tx;
    private final SellerPayoutAdjustments adjustments;

    /** {@code pokOrderId} is what the web checkout form needs; {@code environment} is staging|production. */
    public record View(String id, String state, String currency, BigDecimal amount, String pokOrderId,
                       String checkoutReference, List<Long> orderIds, String environment, String cardBrand,
                       String cardLast4) {
    }

    private record Row(String id, long owner, String hash, long group, BigDecimal amount, String currency,
                       String environment, String pokOrder, String state) {
    }

    public PokCheckoutService(JdbcTemplate jdbc, CurrentUserService current, CheckoutService checkout,
                              PayPalRecoveryTransitions transitions, PokGateway gateway, ObjectMapper json,
                              EntityManager em, PlatformTransactionManager manager,
                              SellerPayoutAdjustments adjustments) {
        this.jdbc = jdbc;
        this.current = current;
        this.checkout = checkout;
        this.transitions = transitions;
        this.gateway = gateway;
        this.json = json;
        this.em = em;
        this.tx = new TransactionTemplate(manager);
        this.adjustments = adjustments;
    }

    private long owner() {
        var user = current.requireCurrentUser();
        if (user.getStatus() != UserStatus.ACTIVE) throw new AccessDeniedException("Active account required");
        return user.getId();
    }

    /** {@code key}: a UUID the client keeps for this attempt, so a retried request never reserves twice. */
    public View create(String key, CreateOrderRequest request) {
        gateway.requireReady();
        uuid(key);
        long owner = owner();
        if (request.getItems() == null || request.getItems().size() > 100) throw new IllegalArgumentException("Too many items");
        String hash = hash(request);
        String environment = gateway.environment();
        String id = tx.execute(status -> {
            jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, owner);
            var existing = jdbc.query("SELECT * FROM pok_checkouts WHERE user_id=? AND request_key=?", this::row, owner, key);
            if (!existing.isEmpty()) {
                Row r = existing.get(0);
                if (!r.hash.equals(hash)) throw new IllegalArgumentException("Checkout key already used for different details");
                return r.id;
            }
            // One open card checkout per buyer, so stock is never reserved twice from two tabs or devices.
            Integer open = jdbc.queryForObject("SELECT COUNT(*) FROM pok_checkouts WHERE user_id=? AND environment=? AND state IN ('CREATING','PENDING')",
                    Integer.class, owner, environment);
            if (open != null && open > 0)
                throw new IllegalArgumentException("Ke një pagesë me kartë të papërfunduar. Përfundoje ose anuloje para se të nisësh një tjetër.");
            var result = checkout.checkout(request, PaymentMethod.CARD);
            em.flush();
            long group = jdbc.queryForObject("SELECT id FROM checkout_groups WHERE checkout_reference=? AND user_id=?",
                    Long.class, result.getCheckoutReference(), owner);
            BigDecimal total = result.getTotalAmount();
            if (total == null || total.signum() <= 0 || total.scale() > 2)
                throw new IllegalArgumentException("Card amount must be positive EUR");
            String created = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO pok_checkouts(id,user_id,request_key,request_hash,checkout_group_id,amount,currency,environment) VALUES(?,?,?,?,?,?,?,?)",
                    created, owner, key, hash, group, total, CURRENCY, environment);
            jdbc.update("UPDATE payments p JOIN orders o ON o.id=p.order_id SET p.method='CARD' WHERE o.checkout_group_id=? AND p.status='PENDING'", group);
            return created;
        });
        // Reservations are committed before the network call.
        return tx.execute(status -> {
            Row r = locked(id);
            if (r.pokOrder == null && "CREATING".equals(r.state)) {
                requireServed(r);
                String reference = jdbc.queryForObject("SELECT checkout_reference FROM checkout_groups WHERE id=?", String.class, r.group);
                JsonNode order = gateway.createOrder(r.id, r.amount, r.currency, "Omnia " + reference);
                String pokOrder = order.path("id").asText("");
                if (!pokOrder.matches("[0-9a-fA-F-]{36}")) throw new IllegalStateException("Invalid POK order response");
                jdbc.update("UPDATE pok_checkouts SET pok_order_id=?,state='PENDING' WHERE id=? AND pok_order_id IS NULL", pokOrder, r.id);
                r = locked(id);
            }
            return view(r);
        });
    }

    /** Reads the order from POK and settles our side. Safe to call any number of times. */
    public View sync(String id) {
        uuid(id);
        long owner = owner();
        return tx.execute(status -> {
            Row r = lockedWithOwner(id);
            if (r.owner != owner) throw new AccessDeniedException("Payment not found");
            return view(reconcile(r));
        });
    }

    public View forOrder(long orderId) {
        long owner = owner();
        return tx.execute(s -> {
            var rows = jdbc.query("SELECT c.* FROM pok_checkouts c JOIN orders o ON o.checkout_group_id=c.checkout_group_id WHERE o.id=? AND c.user_id=?",
                    this::row, orderId, owner);
            if (rows.isEmpty()) throw new AccessDeniedException("Payment not found");
            return view(rows.get(0));
        });
    }

    public View get(String id) {
        uuid(id);
        long owner = owner();
        return tx.execute(s -> {
            Row r = locked(id);
            if (r.owner != owner) throw new AccessDeniedException("Payment not found");
            return view(r);
        });
    }

    /** The buyer's open card checkout of this server's environment, or null. */
    public View latest() {
        long owner = owner();
        String environment = gateway.environment();
        return tx.execute(s -> {
            var rows = jdbc.query("SELECT * FROM pok_checkouts WHERE user_id=? AND environment=COALESCE(?,environment) AND state IN ('CREATING','PENDING') ORDER BY created_at DESC LIMIT 1",
                    this::row, owner, environment);
            return rows.isEmpty() ? null : view(rows.get(0));
        });
    }

    /** Cancels an unpaid card checkout: POK first, then our orders and stock. */
    public View abandon(String id) {
        uuid(id);
        long owner = owner();
        return tx.execute(s -> {
            Row r = lockedWithOwner(id);
            if (r.owner != owner) throw new AccessDeniedException("Payment not found");
            if ("ABANDONED".equals(r.state)) return view(r);
            if (!Set.of("CREATING", "PENDING").contains(r.state))
                throw new IllegalArgumentException("Kjo pagesë nuk mund të anulohet këtu.");
            if (r.pokOrder != null) {
                requireServed(r);
                PokRules.Outcome outcome = PokRules.outcome(gateway.status(r.pokOrder), r.pokOrder, r.id, r.amount, r.currency);
                if (outcome == PokRules.Outcome.UNPAID) {
                    try {
                        gateway.cancel(r.pokOrder, "Buyer cancelled on Omnia");
                    } catch (PokGateway.Failure failure) {
                        // Paid or closed in the meantime: decide from POK's answer, not from the refusal.
                        outcome = PokRules.outcome(gateway.status(r.pokOrder), r.pokOrder, r.id, r.amount, r.currency);
                        if (outcome == PokRules.Outcome.UNPAID) throw failure;
                    }
                    outcome = PokRules.Outcome.CLOSED;
                }
                if (outcome != PokRules.Outcome.CLOSED) {
                    // Paid (or something unexpected): settle instead of cancelling.
                    return view(reconcile(r));
                }
            }
            cancelUnpaid(r, owner);
            return view(locked(id));
        });
    }

    /**
     * Signed POK order event. The signature is checked on the raw bytes; the event only says
     * "look again": the order is re-read from POK before anything changes.
     */
    public void webhook(String rawBody, String signature, String eventId) {
        if (!gateway.ready()) throw new IllegalStateException("POK is not configured");
        if (!PokRules.signatureValid(rawBody, signature, gateway.webhookSecret(), System.currentTimeMillis() / 1000))
            throw new AccessDeniedException("Invalid POK signature");
        JsonNode event;
        try {
            event = json.readTree(rawBody);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid POK event");
        }
        String id = eventId != null && eventId.matches("[A-Za-z0-9-]{1,64}") ? eventId : event.path("id").asText("");
        String type = event.path("type").asText("");
        String pokOrder = event.path("data").path("order").path("id").asText("");
        if (!pokOrder.matches("[0-9a-fA-F-]{36}")) return;
        tx.executeWithoutResult(s -> {
            if (id.matches("[A-Za-z0-9-]{1,64}")) {
                int fresh = jdbc.update("INSERT IGNORE INTO pok_webhook_events(event_id,event_type,pok_order_id) VALUES(?,?,?)",
                        id, type.length() > 40 ? type.substring(0, 40) : type, pokOrder);
                if (fresh == 0) return;   // already handled
            }
            var ids = jdbc.queryForList("SELECT id FROM pok_checkouts WHERE pok_order_id=? AND environment=?",
                    String.class, pokOrder, gateway.environment());
            for (String checkoutId : ids) reconcile(lockedWithOwner(checkoutId));
        });
    }

    /**
     * POK sends no event when an unpaid order expires (60 minutes), so open checkouts older than that
     * are re-read here: expired ones release their reservation, paid ones whose event was lost settle.
     * Each checkout is its own transaction; one failure never blocks the others.
     */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${omnia.pok.reconcile-ms:600000}", initialDelay = 120000)
    public void reconcileStale() {
        String environment = gateway.environment();
        if (environment == null) return;
        List<String> ids = jdbc.queryForList(
                "SELECT id FROM pok_checkouts WHERE environment=? AND state='PENDING' AND created_at<DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 65 MINUTE) ORDER BY created_at LIMIT 50",
                String.class, environment);
        for (String id : ids) {
            try {
                tx.executeWithoutResult(s -> reconcile(lockedWithOwner(id)));
            } catch (RuntimeException failed) {
                log.warn("POK reconcile failed checkout={}: {}", id, failed.getMessage());
            }
        }
        // The POK order was never created (POK down or the request failed): nobody can pay it, so the
        // reservation is released. An order POK made but never told us about cannot be paid either
        // (the buyer never got its ID) and expires there by itself.
        List<String> stuck = jdbc.queryForList(
                "SELECT id FROM pok_checkouts WHERE environment=? AND state='CREATING' AND pok_order_id IS NULL AND created_at<DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 15 MINUTE) ORDER BY created_at LIMIT 50",
                String.class, environment);
        for (String id : stuck) {
            try {
                tx.executeWithoutResult(s -> {
                    Row r = lockedWithOwner(id);
                    if ("CREATING".equals(r.state) && r.pokOrder == null) cancelUnpaid(r, null);
                });
            } catch (RuntimeException failed) {
                log.warn("POK release failed checkout={}: {}", id, failed.getMessage());
            }
        }
    }

    /** Provider truth → our state. Caller holds the checkout row lock. */
    private Row reconcile(Row r) {
        if (r.pokOrder == null || Set.of("ABANDONED", "REVIEW").contains(r.state)) return r;
        requireServed(r);
        JsonNode order = gateway.status(r.pokOrder);
        PokRules.Outcome outcome = PokRules.outcome(order, r.pokOrder, r.id, r.amount, r.currency);
        switch (outcome) {
            case UNPAID -> {
                return r;
            }
            case CLOSED -> {
                // Expired or cancelled at POK without payment: release the reservation.
                if ("PENDING".equals(r.state)) cancelUnpaid(r, null);
            }
            case PAID -> {
                if (!"PAID".equals(r.state)) settlePaid(r, order);
            }
            case REFUNDED -> {
                if (!"REFUNDED".equals(r.state)) {
                    List<Long> orders = lockOrders(r);
                    jdbc.update("UPDATE payments SET status='REFUNDED' WHERE order_id IN (" + marks(orders) + ") AND method='CARD'", orders.toArray());
                    jdbc.update("UPDATE pok_checkouts SET state='REFUNDED' WHERE id=?", r.id);
                    adjustments.recordRefund(r.group, r.amount, SellerPayoutAdjustments.SOURCE_REFUND);
                }
            }
            case PARTIALLY_REFUNDED -> {
                // Partial refunds need a person: the payments stay as they are and the checkout leaves
                // automatic handling; sellers already paid out owe the refunded part.
                lockOrders(r);
                jdbc.update("UPDATE pok_checkouts SET state='REVIEW' WHERE id=?", r.id);
                BigDecimal refunded = PokRules.refunded(order);
                if (refunded != null && refunded.signum() > 0)
                    adjustments.recordRefund(r.group, refunded, SellerPayoutAdjustments.SOURCE_PARTIAL_REFUND);
                else log.warn("POK partial refund amount unreadable checkout={}; payout adjustments need manual review", r.id);
            }
            case MISMATCH -> {
                log.warn("POK order {} does not match checkout {}; moved to REVIEW", r.pokOrder, r.id);
                jdbc.update("UPDATE pok_checkouts SET state='REVIEW' WHERE id=? AND state<>'PAID'", r.id);
            }
        }
        return locked(r.id);
    }

    private void settlePaid(Row r, JsonNode order) {
        List<Long> orders = lockOrders(r);
        String transaction = order.path("transactionId").asText("");
        if (transaction.isBlank()) transaction = r.pokOrder;
        List<Object> args = new java.util.ArrayList<>(List.of(transaction));
        args.addAll(orders);
        jdbc.update("UPDATE payments SET status='SUCCESS',transaction_id=?,paid_at=COALESCE(paid_at,UTC_TIMESTAMP()) WHERE order_id IN ("
                + marks(orders) + ") AND method='CARD' AND status='PENDING'", args.toArray());
        JsonNode card = order.path("card");
        String brand = card.path("brand").asText("");
        jdbc.update("UPDATE pok_checkouts SET state='PAID',card_brand=?,card_last4=? WHERE id=?",
                brand.isBlank() ? null : brand.length() > 24 ? brand.substring(0, 24) : brand,
                PokRules.last4(card.path("hiddenNumber").asText(null)), r.id);
    }

    /** Cancels the group's orders, restores stock once, fails the card payments. */
    private void cancelUnpaid(Row r, Long actor) {
        List<PayPalRecoveryTransitions.GroupOrder> orders = transitions.lockGroupOf(r.owner, r.group);
        if (PayPalRecoveryTransitions.shippedOrDelivered(orders))
            throw new IllegalStateException("Shipped or delivered orders need manual handling");
        List<Long> ids = orders.stream().map(PayPalRecoveryTransitions.GroupOrder::id).toList();
        if (!PayPalRecoveryTransitions.anyCancelled(orders)) {
            transitions.cancelOrdersRestoringStock(orders, r.owner, actor);
        }
        jdbc.update("UPDATE payments SET status='FAILED' WHERE order_id IN (" + marks(ids) + ") AND method='CARD' AND status='PENDING'", ids.toArray());
        jdbc.update("UPDATE pok_checkouts SET state='ABANDONED' WHERE id=?", r.id);
        transitions.notifyCancelled(orders);
    }

    private List<Long> lockOrders(Row r) {
        List<PayPalRecoveryTransitions.GroupOrder> orders;
        try {
            orders = transitions.lockGroupOf(r.owner, r.group);
        } catch (com.omnia.backend.common.exception.ConflictException changed) {
            throw new IllegalStateException("Checkout changed; manual review required");
        }
        if (!PayPalRecoveryTransitions.totalsMatch(orders, r.amount))
            throw new IllegalStateException("Checkout changed; manual review required");
        return orders.stream().map(PayPalRecoveryTransitions.GroupOrder::id).toList();
    }

    /** A checkout is only ever sent to the POK environment it was created in. */
    private void requireServed(Row r) {
        String served = gateway.environment();
        if (served == null || !served.equals(r.environment))
            throw new IllegalStateException("This card checkout belongs to POK " + r.environment + " and cannot be processed by this server");
    }

    private View view(Row r) {
        String ref = jdbc.queryForObject("SELECT checkout_reference FROM checkout_groups WHERE id=?", String.class, r.group);
        Map<String, Object> card = jdbc.queryForMap("SELECT card_brand,card_last4 FROM pok_checkouts WHERE id=?", r.id);
        return new View(r.id, r.state, r.currency, r.amount, Set.of("CREATING", "PENDING").contains(r.state) ? r.pokOrder : null,
                ref, orderIds(r.group), r.environment, (String) card.get("card_brand"), (String) card.get("card_last4"));
    }

    private List<Long> orderIds(long group) {
        return jdbc.queryForList("SELECT id FROM orders WHERE checkout_group_id=? ORDER BY id", Long.class, group);
    }

    /**
     * Same global lock order as creation and PayPal: the buyer's users row first, then the checkout
     * row, then orders and products. Every path that may cancel or settle takes it this way.
     */
    private Row lockedWithOwner(String id) {
        var owners = jdbc.queryForList("SELECT user_id FROM pok_checkouts WHERE id=?", Long.class, id);
        if (owners.isEmpty()) throw new AccessDeniedException("Payment not found");
        transitions.lockUsers(owners);
        return locked(id);
    }

    private Row locked(String id) {
        var rows = jdbc.query("SELECT * FROM pok_checkouts WHERE id=? FOR UPDATE", this::row, id);
        if (rows.isEmpty()) throw new AccessDeniedException("Payment not found");
        return rows.get(0);
    }

    private Row row(ResultSet r, int n) throws SQLException {
        return new Row(r.getString("id"), r.getLong("user_id"), r.getString("request_hash"), r.getLong("checkout_group_id"),
                r.getBigDecimal("amount"), r.getString("currency"), r.getString("environment"), r.getString("pok_order_id"),
                r.getString("state"));
    }

    private static String marks(List<?> values) {
        return String.join(",", Collections.nCopies(values.size(), "?"));
    }

    private String hash(Object body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid checkout request");
        }
    }

    private static void uuid(String id) {
        if (id == null || !UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid checkout key");
    }
}
