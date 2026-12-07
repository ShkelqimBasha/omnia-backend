package com.omnia.backend.delivery;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.service.interfaces.OrderService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Couriers and deliveries.
 *
 * <ul>
 *   <li>Omnia couriers (organization NULL) are added by SUPER_ADMIN; a shop's couriers by whoever may
 *       manage that shop's team.</li>
 *   <li>SUPER_ADMIN assigns any order to an Omnia courier or to a courier of the order's shop; a shop
 *       assigns its own orders to its own couriers. Only confirmed, undelivered orders.</li>
 *   <li>The courier marks PICKED_UP (order becomes SHIPPED), ON_THE_WAY, DELIVERED (order DELIVERED;
 *       cash on delivery becomes paid, with the amount they collected) or FAILED (with a reason).
 *       After FAILED they try again or mark RETURNED (parcel back at the shop: the order is cancelled
 *       and its stock returns).</li>
 * </ul>
 * Order status changes go through OrderService, so history, notifications, stock and payment guards
 * stay exactly as for a shop changing the status by hand.
 */
@Service
public class CourierService {

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final OrganizationAccessService access;
    private final OrderService orders;

    public CourierService(JdbcTemplate jdbc, CurrentUserService current, OrganizationAccessService access,
                          OrderService orders) {
        this.jdbc = jdbc;
        this.current = current;
        this.access = access;
        this.orders = orders;
    }

    // ------------------------------------------------------------------ views

    /**
     * {@code collected}: cash taken on delivered orders; {@code handedOver}: what they gave back;
     * {@code balance}: what they still hold.
     */
    public record CourierView(long id, long userId, String name, String username, String email, String phone,
                              Long organizationId, int openDeliveries, BigDecimal collected, BigDecimal handedOver,
                              BigDecimal balance) {
    }

    public record CashView(BigDecimal collected, BigDecimal handedOver, BigDecimal balance) {
    }

    /** What a buyer sees about the courier of their order; the phone only while the parcel is on its way. */
    public record BuyerView(long orderId, String courierName, String courierPhone, String status, LocalDateTime updatedAt) {
    }

    private com.omnia.backend.service.impl.NotificationWriter notifications;

    /** Optional so plain tests keep their constructor. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotifications(com.omnia.backend.service.impl.NotificationWriter notifications) {
        this.notifications = notifications;
    }

    public record Item(String name, int quantity, String variant) {
    }

    public record DeliveryView(long orderId, String status, String orderStatus, String failureReason,
                               String customerName, String customerPhone, String address, BigDecimal latitude,
                               BigDecimal longitude, String notes, String deliveryMethod, BigDecimal total,
                               String paymentMethod, String paymentStatus, BigDecimal cashToCollect,
                               BigDecimal cashCollected, String shopName, String shopPhone, String shopAddress,
                               List<Item> items, LocalDateTime assignedAt, LocalDateTime updatedAt,
                               long courierId, String courierName) {
    }

    /** For order lists in the panels: who carries an order and how far it got. */
    public record DeliverySummary(long orderId, long courierId, String courierName, String status,
                                  String failureReason, BigDecimal cashCollected, LocalDateTime updatedAt) {
    }

    // ------------------------------------------------------------------ couriers

    @Transactional(readOnly = true)
    public List<CourierView> omniaCouriers() {
        requirePlatformAdmin();
        return couriers(null);
    }

    @Transactional(readOnly = true)
    public List<CourierView> shopCouriers(long organizationId) {
        access.requireCanManageOrders(organizationId);
        return couriers(organizationId);
    }

    @Transactional
    public CourierView addOmniaCourier(String login) {
        User admin = requirePlatformAdmin();
        return add(null, login, admin.getId());
    }

    @Transactional
    public CourierView addShopCourier(long organizationId, String login) {
        access.requireCanManageMembers(organizationId);
        return add(organizationId, login, current.requireCurrentUser().getId());
    }

    @Transactional
    public void removeOmniaCourier(long courierId) {
        requirePlatformAdmin();
        remove(courierId, null);
    }

    @Transactional
    public void removeShopCourier(long organizationId, long courierId) {
        access.requireCanManageMembers(organizationId);
        remove(courierId, organizationId);
    }

    private List<CourierView> couriers(Long organizationId) {
        return jdbc.query("""
                SELECT c.id, c.user_id, u.first_name, u.last_name, u.username, u.email, u.phone, c.organization_id,
                       (SELECT COUNT(*) FROM order_deliveries d JOIN orders o ON o.id=d.order_id
                         WHERE d.courier_id=c.id AND d.status<>'DELIVERED' AND o.status<>'CANCELLED') AS open_count,
                       (SELECT COALESCE(SUM(d.cash_collected),0) FROM order_deliveries d
                         WHERE d.courier_id=c.id AND d.status='DELIVERED') AS collected,
                       (SELECT COALESCE(SUM(h.amount),0) FROM courier_cash_handovers h WHERE h.courier_id=c.id) AS handed
                  FROM couriers c JOIN users u ON u.id=c.user_id
                 WHERE c.active=TRUE AND c.scope_id=?
                 ORDER BY u.first_name, u.username""",
                (r, n) -> new CourierView(r.getLong("id"), r.getLong("user_id"),
                        fullName(r.getString("first_name"), r.getString("last_name"), r.getString("username")),
                        r.getString("username"), r.getString("email"), r.getString("phone"),
                        (Long) r.getObject("organization_id", Long.class), r.getInt("open_count"),
                        r.getBigDecimal("collected"), r.getBigDecimal("handed"),
                        r.getBigDecimal("collected").subtract(r.getBigDecimal("handed"))),
                organizationId == null ? 0L : organizationId);
    }

    private CourierView add(Long organizationId, String login, Long addedBy) {
        String value = login == null ? "" : login.trim();
        if (value.isEmpty() || value.length() > 150) throw new IllegalArgumentException("Shkruaj email-in ose emrin e përdoruesit të korrierit.");
        List<Long> users = jdbc.queryForList(
                "SELECT id FROM users WHERE (LOWER(email)=? OR LOWER(username)=?) AND status='ACTIVE' AND email_verified=TRUE",
                Long.class, value.toLowerCase(Locale.ROOT), value.toLowerCase(Locale.ROOT));
        if (users.size() != 1) throw new IllegalArgumentException("Nuk u gjet asnjë llogari aktive me këtë email ose emër përdoruesi.");
        long userId = users.get(0);
        int updated = jdbc.update("UPDATE couriers SET active=TRUE, added_by_user_id=? WHERE user_id=? AND scope_id=?",
                addedBy, userId, organizationId == null ? 0L : organizationId);
        if (updated == 0) {
            jdbc.update("INSERT INTO couriers(user_id, organization_id, scope_id, added_by_user_id) VALUES(?,?,?,?)",
                    userId, organizationId, organizationId == null ? 0L : organizationId, addedBy);
        }
        return couriers(organizationId).stream().filter(c -> c.userId() == userId).findFirst()
                .orElseThrow(() -> new IllegalStateException("Courier not saved"));
    }

    private void remove(long courierId, Long organizationId) {
        List<Long> found = jdbc.queryForList("SELECT id FROM couriers WHERE id=? AND scope_id=? AND active=TRUE FOR UPDATE",
                Long.class, courierId, organizationId == null ? 0L : organizationId);
        if (found.isEmpty()) throw new ResourceNotFoundException("Korrieri nuk u gjet.");
        Integer carrying = jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_deliveries d JOIN orders o ON o.id=d.order_id
                 WHERE d.courier_id=? AND d.status IN ('PICKED_UP','ON_THE_WAY','FAILED') AND o.status<>'CANCELLED'""",
                Integer.class, courierId);
        if (carrying != null && carrying > 0)
            throw new IllegalArgumentException("Ky korrier ka porosi me vete. Caktoja dikujt tjetër ose prit sa t'i dorëzojë.");
        // Deliveries not picked up yet simply lose their courier; someone assigns them again.
        jdbc.update("DELETE FROM order_deliveries WHERE courier_id=? AND status='ASSIGNED'", courierId);
        jdbc.update("UPDATE couriers SET active=FALSE WHERE id=?", courierId);
    }

    // ------------------------------------------------------------------ assignment

    /** SUPER_ADMIN: any order, to an Omnia courier or one of the order's shop. null removes the courier. */
    @Transactional
    public DeliverySummary assignAsAdmin(long orderId, Long courierId) {
        User admin = requirePlatformAdmin();
        Map<String, Object> order = lockOrder(orderId);
        Long shop = order.get("organization_id") == null ? null : ((Number) order.get("organization_id")).longValue();
        return assign(order, courierId, admin, shop, true);
    }

    /** A shop: its own orders, to its own couriers. */
    @Transactional
    public DeliverySummary assignAsShop(long organizationId, long orderId, Long courierId) {
        access.requireCanManageOrders(organizationId);
        Map<String, Object> order = lockOrder(orderId);
        Object shop = order.get("organization_id");
        if (shop == null || ((Number) shop).longValue() != organizationId) throw new ResourceNotFoundException("Order not found");
        return assign(order, courierId, current.requireCurrentUser(), organizationId, false);
    }

    private DeliverySummary assign(Map<String, Object> order, Long courierId, User by, Long shop, boolean omniaAllowed) {
        long orderId = ((Number) order.get("id")).longValue();
        List<Map<String, Object>> existing = jdbc.queryForList("SELECT courier_id, status FROM order_deliveries WHERE order_id=? FOR UPDATE", orderId);
        String status = existing.isEmpty() ? null : (String) existing.get(0).get("status");
        if (CourierRules.DELIVERED.equals(status)) throw new IllegalArgumentException("Kjo porosi është dorëzuar tashmë.");
        if (courierId == null) {
            if (status != null && CourierRules.carrying(status))
                throw new IllegalArgumentException("Korrieri e ka marrë porosinë; nuk mund t'i hiqet.");
            jdbc.update("DELETE FROM order_deliveries WHERE order_id=?", orderId);
            return null;
        }
        if (!CourierRules.ASSIGNABLE_ORDER.contains((String) order.get("status")))
            throw new IllegalArgumentException("Konfirmo porosinë para se t'ia caktosh një korrieri.");
        List<Map<String, Object>> courier = jdbc.queryForList("SELECT id, organization_id FROM couriers WHERE id=? AND active=TRUE", courierId);
        if (courier.isEmpty()) throw new ResourceNotFoundException("Korrieri nuk u gjet.");
        Object courierShop = courier.get(0).get("organization_id");
        boolean omnia = courierShop == null;
        boolean sameShop = courierShop != null && shop != null && ((Number) courierShop).longValue() == shop;
        if (!(sameShop || (omnia && omniaAllowed))) throw new AccessDeniedException("Ky korrier nuk mund ta marrë këtë porosi.");
        boolean changed = false;
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO order_deliveries(order_id, courier_id, assigned_by_user_id) VALUES(?,?,?)", orderId, courierId, by.getId());
            changed = true;
        } else if (((Number) existing.get(0).get("courier_id")).longValue() != courierId) {
            // Handing over: a parcel already picked up keeps its progress with the new courier.
            jdbc.update("UPDATE order_deliveries SET courier_id=?, assigned_by_user_id=?, assigned_at=CURRENT_TIMESTAMP WHERE order_id=?",
                    courierId, by.getId(), orderId);
            changed = true;
        }
        if (changed && notifications != null) {
            long courierUser = jdbc.queryForObject("SELECT user_id FROM couriers WHERE id=?", Long.class, courierId);
            String shopName = jdbc.queryForList("SELECT COALESCE(organization_name, '') FROM orders WHERE id=?", String.class, orderId)
                    .stream().findFirst().orElse("");
            notifications.courierAssigned(courierUser, courierId, orderId,
                    "Porosia #" + orderId + (shopName.isBlank() ? "" : " · " + shopName));
        }
        return summaries("d.order_id=?", orderId).get(0);
    }

    /** Deliveries of these orders (for the order lists of the admin and shop panels). */
    @Transactional(readOnly = true)
    public List<DeliverySummary> forAdmin() {
        requirePlatformAdmin();
        return summaries("o.status<>'CANCELLED'");
    }

    @Transactional(readOnly = true)
    public List<DeliverySummary> forShop(long organizationId) {
        access.requireCanManageOrders(organizationId);
        return summaries("o.organization_id=?", organizationId);
    }

    private List<DeliverySummary> summaries(String where, Object... args) {
        return jdbc.query("""
                SELECT d.order_id, d.courier_id, u.first_name, u.last_name, u.username, d.status, d.failure_reason,
                       d.cash_collected, d.updated_at
                  FROM order_deliveries d JOIN orders o ON o.id=d.order_id
                  JOIN couriers c ON c.id=d.courier_id JOIN users u ON u.id=c.user_id
                 WHERE """ + " " + where + " ORDER BY d.updated_at DESC",
                (r, n) -> new DeliverySummary(r.getLong("order_id"), r.getLong("courier_id"),
                        fullName(r.getString("first_name"), r.getString("last_name"), r.getString("username")),
                        r.getString("status"), r.getString("failure_reason"), r.getBigDecimal("cash_collected"),
                        r.getTimestamp("updated_at").toLocalDateTime()),
                args);
    }

    // ------------------------------------------------------------------ the courier

    /** Is the signed-in user a courier (for Omnia or any shop)? */
    @Transactional(readOnly = true)
    public boolean isCourier(Long userId) {
        if (userId == null) return false;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM couriers WHERE user_id=? AND active=TRUE", Integer.class, userId);
        return n != null && n > 0;
    }

    /** My deliveries: everything still open, and what I delivered in the last 7 days. */
    @Transactional(readOnly = true)
    public List<DeliveryView> myDeliveries() {
        User me = current.requireCurrentUser();
        return deliveries("c.user_id=? AND c.active=TRUE AND o.status<>'CANCELLED' AND "
                + "(d.status NOT IN ('DELIVERED','RETURNED') OR COALESCE(d.delivered_at, d.updated_at)>=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 7 DAY))", me.getId());
    }

    public record StatusRequest(String status, String reason, BigDecimal cashCollected) {
    }

    @Transactional
    public DeliveryView update(long orderId, StatusRequest request) {
        User me = current.requireCurrentUser();
        String next = request == null || request.status() == null ? "" : request.status().trim().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT d.status, d.courier_id FROM order_deliveries d JOIN couriers c ON c.id=d.courier_id
                 WHERE d.order_id=? AND c.user_id=? AND c.active=TRUE FOR UPDATE""", orderId, me.getId());
        if (rows.isEmpty()) throw new ResourceNotFoundException("Kjo porosi nuk është e jotja.");
        String now = (String) rows.get(0).get("status");
        if (!CourierRules.canMove(now, next)) throw new IllegalArgumentException("Ky hap nuk lejohet tani.");
        Map<String, Object> order = lockOrder(orderId);
        if ("CANCELLED".equals(order.get("status"))) throw new IllegalArgumentException("Porosia është anuluar.");

        switch (next) {
            case CourierRules.PICKED_UP -> {
                moveOrderTo(orderId, (String) order.get("status"), OrderStatus.SHIPPED);
                jdbc.update("UPDATE order_deliveries SET status=?, failure_reason=NULL, picked_up_at=CURRENT_TIMESTAMP WHERE order_id=?", next, orderId);
            }
            case CourierRules.ON_THE_WAY ->
                    jdbc.update("UPDATE order_deliveries SET status=?, failure_reason=NULL WHERE order_id=?", next, orderId);
            case CourierRules.FAILED ->
                    jdbc.update("UPDATE order_deliveries SET status=?, failure_reason=? WHERE order_id=?",
                            next, CourierRules.failureReason(request.reason()), orderId);
            case CourierRules.DELIVERED -> {
                Map<String, Object> payment = jdbc.queryForList("SELECT method, status FROM payments WHERE order_id=?", orderId)
                        .stream().findFirst().orElse(Map.of());
                boolean cod = "CASH_ON_DELIVERY".equals(payment.get("method")) && "PENDING".equals(payment.get("status"));
                BigDecimal cash = CourierRules.cash(request.cashCollected(), cod);
                moveOrderTo(orderId, (String) order.get("status"), OrderStatus.DELIVERED);
                jdbc.update("UPDATE order_deliveries SET status=?, failure_reason=NULL, cash_collected=?, delivered_at=CURRENT_TIMESTAMP WHERE order_id=?",
                        next, cash, orderId);
            }
            case CourierRules.RETURNED -> {
                // The parcel is back at the shop: the order is cancelled and its stock returns. The reason
                // of the failed delivery stays on the row.
                orders.cancelUndeliveredOrder(orderId);
                jdbc.update("UPDATE order_deliveries SET status=? WHERE order_id=?", next, orderId);
            }
            default -> throw new IllegalArgumentException("Ky hap nuk lejohet tani.");
        }
        return deliveries("d.order_id=?", orderId).get(0);
    }

    /** Walks the order forward through OrderService, one allowed step at a time. */
    private void moveOrderTo(long orderId, String from, OrderStatus target) {
        List<OrderStatus> path = switch (from) {
            case "CONFIRMED" -> target == OrderStatus.SHIPPED
                    ? List.of(OrderStatus.PROCESSING, OrderStatus.SHIPPED)
                    : List.of(OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED);
            case "PROCESSING" -> target == OrderStatus.SHIPPED
                    ? List.of(OrderStatus.SHIPPED)
                    : List.of(OrderStatus.SHIPPED, OrderStatus.DELIVERED);
            case "SHIPPED" -> target == OrderStatus.SHIPPED ? List.of() : List.of(OrderStatus.DELIVERED);
            case "DELIVERED" -> List.of();
            default -> throw new IllegalArgumentException("Porosia nuk është gati për dërgim.");
        };
        for (OrderStatus step : path) orders.updateOrderStatusForAdmin(orderId, step);
    }

    private List<DeliveryView> deliveries(String where, Object... args) {
        List<DeliveryView> out = new ArrayList<>();
        Map<Long, List<Item>> items = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT d.order_id, d.status, o.status AS order_status, d.failure_reason, o.shipping_name, o.shipping_phone,
                       o.shipping_address, o.shipping_latitude, o.shipping_longitude, o.order_notes, o.delivery_method,
                       o.total_amount, p.method AS pay_method, p.status AS pay_status, d.cash_collected,
                       org.name AS shop_name, org.phone AS shop_phone, org.address AS shop_address,
                       d.assigned_at, d.updated_at, d.courier_id, u.first_name, u.last_name, u.username
                  FROM order_deliveries d JOIN orders o ON o.id=d.order_id
                  JOIN couriers c ON c.id=d.courier_id JOIN users u ON u.id=c.user_id
                  LEFT JOIN payments p ON p.order_id=o.id
                  LEFT JOIN organizations org ON org.id=o.organization_id
                 WHERE """ + " " + where + " ORDER BY (d.status IN ('DELIVERED','RETURNED')), d.assigned_at", args);
        if (rows.isEmpty()) return out;
        List<Object> ids = rows.stream().map(r -> r.get("order_id")).toList();
        String marks = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        jdbc.query("SELECT order_id, product_name, quantity, variant_info FROM order_items WHERE order_id IN (" + marks + ") ORDER BY id",
                rs -> {
                    items.computeIfAbsent(rs.getLong("order_id"), k -> new ArrayList<>())
                            .add(new Item(rs.getString("product_name"), rs.getInt("quantity"), rs.getString("variant_info")));
                }, ids.toArray());
        for (Map<String, Object> r : rows) {
            long id = ((Number) r.get("order_id")).longValue();
            boolean codPending = "CASH_ON_DELIVERY".equals(r.get("pay_method")) && "PENDING".equals(r.get("pay_status"));
            BigDecimal total = (BigDecimal) r.get("total_amount");
            out.add(new DeliveryView(id, (String) r.get("status"), (String) r.get("order_status"), (String) r.get("failure_reason"),
                    (String) r.get("shipping_name"), (String) r.get("shipping_phone"), (String) r.get("shipping_address"),
                    (BigDecimal) r.get("shipping_latitude"), (BigDecimal) r.get("shipping_longitude"), (String) r.get("order_notes"),
                    r.get("delivery_method") == null ? null : r.get("delivery_method").toString(), total,
                    (String) r.get("pay_method"), (String) r.get("pay_status"), codPending ? total : BigDecimal.ZERO,
                    (BigDecimal) r.get("cash_collected"), (String) r.get("shop_name"), (String) r.get("shop_phone"),
                    (String) r.get("shop_address"), items.getOrDefault(id, List.of()),
                    time(r.get("assigned_at")), time(r.get("updated_at")), ((Number) r.get("courier_id")).longValue(),
                    fullName((String) r.get("first_name"), (String) r.get("last_name"), (String) r.get("username"))));
        }
        return out;
    }

    // ------------------------------------------------------------------ cash

    public record HandoverRequest(BigDecimal amount, String note) {
    }

    /** SUPER_ADMIN records cash an Omnia courier handed over. */
    @Transactional
    public CourierView handoverToOmnia(long courierId, HandoverRequest request) {
        User admin = requirePlatformAdmin();
        return handover(courierId, null, request, admin.getId());
    }

    /** A shop records cash its courier handed over. */
    @Transactional
    public CourierView handoverToShop(long organizationId, long courierId, HandoverRequest request) {
        access.requireCanManageOrders(organizationId);
        return handover(courierId, organizationId, request, current.requireCurrentUser().getId());
    }

    private CourierView handover(long courierId, Long organizationId, HandoverRequest request, long by) {
        List<Long> found = jdbc.queryForList("SELECT id FROM couriers WHERE id=? AND scope_id=? FOR UPDATE",
                Long.class, courierId, organizationId == null ? 0L : organizationId);
        if (found.isEmpty()) throw new ResourceNotFoundException("Korrieri nuk u gjet.");
        BigDecimal amount = request == null ? null : request.amount();
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2)
            throw new IllegalArgumentException("Shkruaj shumën që dorëzoi korrieri.");
        CashView cash = cash(courierId);
        if (amount.compareTo(cash.balance()) > 0)
            throw new IllegalArgumentException("Korrieri ka vetëm " + cash.balance().toPlainString() + " € me vete.");
        String note = request.note() == null ? null : request.note().trim();
        if (note != null && note.length() > 200) note = note.substring(0, 200);
        jdbc.update("INSERT INTO courier_cash_handovers(courier_id, amount, note, received_by_user_id) VALUES(?,?,?,?)",
                courierId, amount, note == null || note.isEmpty() ? null : note, by);
        return couriers(organizationId).stream().filter(c -> c.id() == courierId).findFirst()
                .orElseThrow(() -> new IllegalStateException("Courier not found after handover"));
    }

    private CashView cash(long courierId) {
        BigDecimal collected = jdbc.queryForObject(
                "SELECT COALESCE(SUM(cash_collected),0) FROM order_deliveries WHERE courier_id=? AND status='DELIVERED'",
                BigDecimal.class, courierId);
        BigDecimal handed = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount),0) FROM courier_cash_handovers WHERE courier_id=?", BigDecimal.class, courierId);
        return new CashView(collected, handed, collected.subtract(handed));
    }

    /** The courier's own cash, over every place they deliver for. */
    @Transactional(readOnly = true)
    public CashView myCash() {
        User me = current.requireCurrentUser();
        BigDecimal collected = BigDecimal.ZERO;
        BigDecimal handed = BigDecimal.ZERO;
        for (Long id : jdbc.queryForList("SELECT id FROM couriers WHERE user_id=?", Long.class, me.getId())) {
            CashView one = cash(id);
            collected = collected.add(one.collected());
            handed = handed.add(one.handedOver());
        }
        return new CashView(collected, handed, collected.subtract(handed));
    }

    // ------------------------------------------------------------------ the buyer

    /** The courier of the signed-in buyer's own order, or null when none is assigned. */
    @Transactional(readOnly = true)
    public BuyerView forBuyer(long orderId) {
        User me = current.requireCurrentUser();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT d.status, d.updated_at, u.first_name, u.last_name, u.username, u.phone
                  FROM order_deliveries d JOIN orders o ON o.id=d.order_id
                  JOIN couriers c ON c.id=d.courier_id JOIN users u ON u.id=c.user_id
                 WHERE d.order_id=? AND o.user_id=? AND o.status<>'CANCELLED'""", orderId, me.getId());
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        String status = (String) r.get("status");
        boolean onTheWay = CourierRules.carrying(status);
        return new BuyerView(orderId,
                fullName((String) r.get("first_name"), (String) r.get("last_name"), (String) r.get("username")),
                onTheWay ? (String) r.get("phone") : null, status, time(r.get("updated_at")));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> lockOrder(long orderId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, organization_id FROM orders WHERE id=? FOR UPDATE", orderId);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Order not found");
        return rows.get(0);
    }

    private User requirePlatformAdmin() {
        User user = current.requireCurrentUser();
        if (!current.hasPlatformAdminAccess(user)) throw new AccessDeniedException("Platform admin access required");
        return user;
    }

    private static LocalDateTime time(Object value) {
        return value instanceof Timestamp t ? t.toLocalDateTime() : value instanceof LocalDateTime l ? l : null;
    }

    static String fullName(String first, String last, String username) {
        String name = ((first == null ? "" : first.trim()) + " " + (last == null ? "" : last.trim())).trim();
        return name.isEmpty() ? username : name;
    }
}
