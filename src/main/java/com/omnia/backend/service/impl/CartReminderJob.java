package com.omnia.backend.service.impl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

/**
 * "Ke lënë diçka në shportë": one in-app notice (and push, through the push outbox) for a buyer
 * whose cart has not changed for {@code after-hours}. A buyer is reminded once per cart state, and
 * again only after the cart changed and {@code min-days-between} days passed since the last
 * reminder. Carts untouched for more than 14 days are left alone.
 */
@Component
public class CartReminderJob {

    private static final Logger LOG = LoggerFactory.getLogger(CartReminderJob.class);
    private static final int BATCH = 200;
    private static final int MAX_AGE_DAYS = 14;

    /** Placeholders: after-hours, min-days-between. */
    private static final String DUE =
            "c.updated_at<=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL ? HOUR)"
                    + " AND c.updated_at>DATE_SUB(UTC_TIMESTAMP(6),INTERVAL " + MAX_AGE_DAYS + " DAY)"
                    + " AND (c.reminded_at IS NULL OR (c.reminded_at<c.updated_at"
                    + " AND c.reminded_at<=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL ? DAY)))";

    private final JdbcTemplate jdbc;
    private final NotificationWriter notifications;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final int afterHours;
    private final int minDaysBetween;

    public CartReminderJob(JdbcTemplate jdbc, NotificationWriter notifications,
                           PlatformTransactionManager transactions,
                           @Value("${omnia.cart-reminder.enabled:true}") boolean enabled,
                           @Value("${omnia.cart-reminder.after-hours:20}") int afterHours,
                           @Value("${omnia.cart-reminder.min-days-between:7}") int minDaysBetween) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.tx = new TransactionTemplate(transactions);
        this.enabled = enabled;
        this.afterHours = Math.max(0, afterHours);
        this.minDaysBetween = Math.max(0, minDaysBetween);
    }

    @Scheduled(fixedDelayString = "${omnia.cart-reminder.poll-ms:1800000}", initialDelayString = "${omnia.cart-reminder.initial-delay-ms:180000}")
    public void scheduled() {
        if (enabled) runOnce();
    }

    /** Returns the number of notices written. */
    public int runOnce() {
        int written = 0;
        long after = 0;
        while (true) {
            // Only active accounts; a disabled or deleted buyer is skipped (and not marked as reminded).
            List<Long> users = jdbc.queryForList(
                    "SELECT c.user_id FROM cart_reminders c JOIN users u ON u.id=c.user_id"
                            + " WHERE c.user_id>? AND u.deleted_at IS NULL AND u.status='ACTIVE' AND " + DUE
                            + " ORDER BY c.user_id LIMIT " + BATCH,
                    Long.class, after, afterHours, minDaysBetween);
            for (Long user : users) {
                try {
                    Boolean sent = tx.execute(status -> remind(user));
                    if (Boolean.TRUE.equals(sent)) written++;
                } catch (RuntimeException e) {
                    // One broken row must not stop the others.
                    LOG.warn("Cart reminder for user {} skipped ({})", user, e.getClass().getSimpleName());
                }
            }
            if (users.size() < BATCH) return written;
            after = users.get(users.size() - 1);
        }
    }

    private boolean remind(long user) {
        // Same lock order as checkout (the buyer's users row first), so the job never deadlocks with an order.
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND deleted_at IS NULL AND status='ACTIVE' FOR UPDATE", Long.class, user).isEmpty()) return false;
        // Re-read under a lock: the cart may have changed or been ordered since the scan.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.item_count,c.product_id,DATE_FORMAT(c.updated_at,'%Y%m%d%H%i%s%f') AS stamp,"
                        + "(SELECT p.name FROM products p WHERE p.id=c.product_id AND p.status='ACTIVE') AS product_name"
                        + " FROM cart_reminders c WHERE c.user_id=? AND " + DUE + " FOR UPDATE",
                user, afterHours, minDaysBetween);
        if (rows.isEmpty()) return false;
        Map<String, Object> row = rows.get(0);
        String name = (String) row.get("product_name");
        // A product that is no longer listed is not linked: the notice then only opens the cart.
        long product = name == null || row.get("product_id") == null ? 0 : ((Number) row.get("product_id")).longValue();
        boolean sent = notifications.cartReminder(user, product, name,
                ((Number) row.get("item_count")).intValue(), String.valueOf(row.get("stamp")));
        jdbc.update("UPDATE cart_reminders SET reminded_at=UTC_TIMESTAMP(6) WHERE user_id=?", user);
        return sent;
    }
}
