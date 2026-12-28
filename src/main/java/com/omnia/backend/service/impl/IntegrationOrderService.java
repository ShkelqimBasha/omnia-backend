package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.response.OrderItemResponse;
import com.omnia.backend.dto.response.OrderResponse;
import com.omnia.backend.entity.Order;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.mapper.OrderMapper;
import com.omnia.backend.repository.OrderItemRepository;
import com.omnia.backend.repository.OrderRepository;
import com.omnia.backend.repository.PaymentRepository;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.security.integration.IntegrationScope;
import com.omnia.backend.service.interfaces.OrderService;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The orders of the token's shop through the integration API: a feed of what changed, one order,
 * and moving an order to its next status.
 *
 * <p>The feed is ordered by the time an order (or its payment) last changed, which the database
 * sets itself. A caller keeps the cursor of the last page and asks for what came after it. The same
 * order comes again whenever it changes, so a caller must treat an order it already has as an
 * update. Changes of the last {@value #SETTLE_SECONDS} seconds are held back, so that one written
 * a moment earlier but saved a moment later is not skipped; a caller that must be certain can also
 * start again from an older point with {@code since}.
 */
@Service
public class IntegrationOrderService {

    public static final int MAX_PAGE_SIZE = 100;
    static final int SETTLE_SECONDS = 10;

    private static final Pattern CURSOR = Pattern.compile("(\\d{1,19})-(\\d{1,19})");
    /** Microseconds since 1970 of the later of the order's and its payment's last change. */
    private static final String CHANGED = """
            CAST(ROUND(UNIX_TIMESTAMP(GREATEST(o.updated_at,
                 COALESCE((SELECT MAX(p.updated_at) FROM payments p WHERE p.order_id=o.id), o.updated_at))) * 1000000)
                 AS UNSIGNED)""";

    public record Shipping(String name, String email, String phone, String address, BigDecimal latitude,
                           BigDecimal longitude) {
    }

    /** {@code externalId}, {@code size} and {@code color}: as the product has them now; null when unknown. */
    public record Line(Long productId, String externalId, Long variantId, String size, String color,
                       String productName, String variantInfo, int quantity, BigDecimal unitPrice,
                       BigDecimal unitPriceLek, BigDecimal subtotal) {
    }

    /** Amounts are in euro, the currency Omnia settles in; {@code lekRate} is the rate the buyer saw. */
    public record OrderView(long id, String checkoutReference, String status, String createdAt, String changedAt,
                            String deliveryMethod, Shipping shipping, String notes, BigDecimal subtotalAmount,
                            BigDecimal shippingFee, BigDecimal expressSurcharge, BigDecimal discountAmount,
                            String couponCode, BigDecimal totalAmount, BigDecimal lekRate, String paymentMethod,
                            String paymentStatus, String paidAt, List<Line> lines) {
    }

    /** {@code nextCursor}: send it as {@code cursor} to continue. {@code hasMore}: ask again now. */
    public record OrderPage(List<OrderView> items, String nextCursor, boolean hasMore) {
    }

    /** {@code applied} false: the order was not in the expected status, nothing changed. */
    public record StatusResult(boolean applied, OrderView order) {
    }

    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final PaymentRepository payments;
    private final OrderService orderService;

    public IntegrationOrderService(JdbcTemplate jdbc, EntityManager em, OrderRepository orders,
                                   OrderItemRepository items, PaymentRepository payments, OrderService orderService) {
        this.jdbc = jdbc;
        this.em = em;
        this.orders = orders;
        this.items = items;
        this.payments = payments;
        this.orderService = orderService;
    }

    /**
     * Orders that changed after the cursor, oldest change first. Without a cursor: from
     * {@code since} (an instant such as 2026-01-31T10:00:00Z), or from the shop's first order.
     */
    @Transactional(readOnly = true)
    public OrderPage changes(IntegrationPrincipal principal, String cursor, String since, int limit) {
        principal.require(IntegrationScope.ORDERS_READ);
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        long afterChanged = 0;
        long afterId = 0;
        if (cursor != null && !cursor.isBlank()) {
            Matcher parts = CURSOR.matcher(cursor.trim());
            if (!parts.matches()) {
                throw new IllegalArgumentException("The cursor is not one this API gave out");
            }
            try {
                afterChanged = Long.parseLong(parts.group(1));
                afterId = Long.parseLong(parts.group(2));
            } catch (NumberFormatException tooLarge) {
                throw new IllegalArgumentException("The cursor is not one this API gave out");
            }
        } else if (since != null && !since.isBlank()) {
            Instant from;
            try {
                from = Instant.parse(since.trim());
            } catch (java.time.format.DateTimeParseException invalid) {
                throw new IllegalArgumentException("since must be an instant such as 2026-01-31T10:00:00Z");
            }
            if (from.getEpochSecond() < 0) {
                throw new IllegalArgumentException("since is too far in the past");
            }
            // Strictly after: one microsecond before the instant, with the highest id.
            afterChanged = Math.max(0, from.getEpochSecond() * 1_000_000L + from.getNano() / 1000 - 1);
            afterId = Long.MAX_VALUE;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id, c.changed FROM (
                    SELECT o.id, %s AS changed FROM orders o WHERE o.organization_id=?
                ) c
                 WHERE (c.changed > ? OR (c.changed = ? AND c.id > ?))
                   AND c.changed <= CAST(ROUND(UNIX_TIMESTAMP(NOW(6)) * 1000000) AS UNSIGNED) - ?
                 ORDER BY c.changed, c.id LIMIT ?""".formatted(CHANGED),
                principal.organizationId(), afterChanged, afterChanged, afterId, SETTLE_SECONDS * 1_000_000L,
                limit + 1);
        boolean more = rows.size() > limit;
        List<OrderView> page = new ArrayList<>();
        String next = cursor == null || cursor.isBlank() ? null : cursor.trim();
        for (Map<String, Object> row : more ? rows.subList(0, limit) : rows) {
            long id = ((Number) row.get("id")).longValue();
            long changed = ((Number) row.get("changed")).longValue();
            page.add(view(id, changed));
            next = changed + "-" + id;
        }
        return new OrderPage(page, next, more);
    }

    @Transactional(readOnly = true)
    public OrderView get(IntegrationPrincipal principal, long orderId) {
        principal.require(IntegrationScope.ORDERS_READ);
        return view(own(principal, orderId, false), null);
    }

    /**
     * Moves an order to another status under the same rules as the shop's own staff (the allowed
     * steps, stock put back on cancellation, the payment guards). With {@code expected}, only if
     * the order is in that status now. The order row is locked, so two callers cannot both move it.
     */
    @Transactional
    public StatusResult setStatus(IntegrationPrincipal principal, long orderId, OrderStatus status,
                                  OrderStatus expected) {
        principal.require(IntegrationScope.ORDERS_WRITE);
        if (status == null) {
            throw new IllegalArgumentException("Order status is required");
        }
        long id = own(principal, orderId, true);
        if (expected != null) {
            String current = jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, id);
            if (!expected.name().equals(current)) {
                return new StatusResult(false, view(id, null));
            }
        }
        orderService.updateOrderStatusForAdmin(id, status);
        em.flush();
        return new StatusResult(true, view(id, null));
    }

    /** The order's id if it belongs to the token's shop; "not found" otherwise, as if it did not exist. */
    private long own(IntegrationPrincipal principal, long orderId, boolean lock) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM orders WHERE id=? AND organization_id=?" + (lock ? " FOR UPDATE" : ""), Long.class,
                orderId, principal.organizationId());
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException("Order not found");
        }
        return ids.get(0);
    }

    private OrderView view(long id, Long changed) {
        Order order = orders.findById(id).orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        OrderResponse r = OrderMapper.toResponse(order, items.findByOrderId(id), payments.findByOrderId(id).orElse(null));
        // The status as stored now, and the change time, come from the database.
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT o.status, " + CHANGED + " AS changed FROM orders o WHERE o.id=?", id);
        long micros = changed != null ? changed : ((Number) row.get("changed")).longValue();
        List<Line> lines = new ArrayList<>();
        if (r.getItems() != null) {
            for (OrderItemResponse item : r.getItems()) {
                lines.add(line(order, item));
            }
        }
        return new OrderView(id, r.getCheckoutReference(), (String) row.get("status"),
                r.getCreatedAt() == null ? null : r.getCreatedAt().toString(),
                Instant.ofEpochSecond(micros / 1_000_000, (micros % 1_000_000) * 1000).toString(),
                r.getDeliveryMethod() == null ? null : r.getDeliveryMethod().name(),
                new Shipping(r.getShippingName(), r.getShippingEmail(), r.getShippingPhone(), r.getShippingAddress(),
                        r.getShippingLatitude(), r.getShippingLongitude()),
                r.getOrderNotes(), r.getSubtotalAmount(), r.getShippingFee(), r.getExpressSurcharge(),
                r.getDiscountAmount(), r.getCouponCode(), r.getTotalAmount(), r.getLekRate(),
                r.getPaymentMethod() == null ? null : r.getPaymentMethod().name(),
                r.getPaymentStatus() == null ? null : r.getPaymentStatus().name(),
                r.getPaidAt() == null ? null : r.getPaidAt().toString(), lines);
    }

    private Line line(Order order, OrderItemResponse item) {
        String externalId = null;
        String size = null;
        String color = null;
        Long shop = order.getOrganization() == null ? null : order.getOrganization().getId();
        if (item.getProductId() != null && shop != null) {
            // Only a product that is still the shop's own.
            externalId = jdbc.queryForList("SELECT external_id FROM products WHERE id=? AND organization_id=?",
                    String.class, item.getProductId(), shop).stream().findFirst().orElse(null);
            if (item.getVariantId() != null) {
                List<Map<String, Object>> variant = jdbc.queryForList(
                        "SELECT variant_value, color FROM product_variants WHERE id=? AND product_id=?",
                        item.getVariantId(), item.getProductId());
                if (!variant.isEmpty()) {
                    size = (String) variant.get(0).get("variant_value");
                    String stored = (String) variant.get(0).get("color");
                    color = stored == null || stored.isBlank() ? null : stored;
                }
            }
        }
        return new Line(item.getProductId(), externalId, item.getVariantId(), size, color, item.getProductName(),
                item.getVariantInfo(), item.getQuantity() == null ? 0 : item.getQuantity(), item.getUnitPrice(),
                item.getUnitPriceLek(), item.getSubtotal());
    }
}
