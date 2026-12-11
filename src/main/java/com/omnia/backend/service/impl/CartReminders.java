package com.omnia.backend.service.impl;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the cart reminder job knows about a buyer's cart: one row per user in {@code cart_reminders}
 * (number of lines, one product for the label, when the cart last changed). Times are UTC.
 */
@Service
public class CartReminders {

    public static final int MAX_ITEMS = 999;

    private final JdbcTemplate jdbc;

    public CartReminders(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The cart changed. Nothing in it deletes the row; otherwise the row is written with
     * {@code updated_at} = now and {@code reminded_at} left as it was. A product that does not
     * exist or is not listed is stored as "no product".
     */
    @Transactional
    public void cartChanged(long userId, int itemCount, Long productId) {
        if (itemCount <= 0) {
            clear(userId);
            return;
        }
        Long product = productId == null ? null : jdbc.queryForList(
                "SELECT id FROM products WHERE id=? AND status='ACTIVE'", Long.class, productId)
                .stream().findFirst().orElse(null);
        jdbc.update("INSERT INTO cart_reminders(user_id,item_count,product_id,updated_at) VALUES(?,?,?,UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE item_count=VALUES(item_count),product_id=VALUES(product_id),updated_at=VALUES(updated_at)",
                userId, Math.min(itemCount, MAX_ITEMS), product);
    }

    /** The cart is empty or the buyer ordered: no reminder. */
    @Transactional
    public void clear(long userId) {
        jdbc.update("DELETE FROM cart_reminders WHERE user_id=?", userId);
    }
}
