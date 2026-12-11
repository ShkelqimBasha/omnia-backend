package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.AddToCartRequest;
import com.omnia.backend.dto.request.CreateOrderItemRequest;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.request.UpdateCartItemRequest;
import com.omnia.backend.dto.response.CartResponse;
import com.omnia.backend.entity.*;
import com.omnia.backend.enums.*;
import com.omnia.backend.integration.AbstractIntegrationTest;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.service.interfaces.CartService;
import com.omnia.backend.service.interfaces.CheckoutService;
import com.omnia.backend.service.interfaces.OrderService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cart reminder ("Ke lënë diçka në shportë"): PUT /api/cart/reminder, the writes of the server cart,
 * the timing rules of {@link CartReminderJob}, the notice in the inbox and as a push, and the row
 * disappearing when the buyer orders.
 */
@Transactional
class CartReminderIntegrationTest extends AbstractIntegrationTest {

    @Autowired private EntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CartReminderJob job;
    @Autowired private CartReminders reminders;
    @Autowired private CartService cartService;
    @Autowired private CheckoutService checkoutService;
    @Autowired private OrderService orderService;
    @Autowired private PlatformTransactionManager transactions;

    private CurrentUserService current;
    private NotificationInbox inbox;
    private User buyer;
    private Organization seller;
    private Category category;
    private Product lamp;
    private Product chair;

    @BeforeEach
    void setUp() {
        current = mock(CurrentUserService.class);
        inbox = new NotificationInbox(jdbc, current, em);
        buyer = newUser();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        seller = Organization.builder().name("Shtëpia " + suffix).slug("shtepia-" + suffix)
                .status(OrganizationStatus.ACTIVE).build();
        em.persist(seller);
        category = Category.builder().name("Shtëpi " + suffix).status(CategoryStatus.ACTIVE)
                .kind(CategoryKind.GENERAL).build();
        em.persist(category);
        lamp = product("Llambë tavoline", ProductStatus.ACTIVE);
        chair = product("Karrige druri", ProductStatus.ACTIVE);
        em.flush();
        when(current.requireCurrentUser()).thenReturn(buyer);
        when(current.hasPlatformAdminAccess(buyer)).thenReturn(false);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------------ PUT /api/cart/reminder

    @Test
    void putStoresTheCartKeepsRemindedAtAndDeletesOnZero() throws Exception {
        putReminder("{\"itemCount\":2,\"productId\":" + lamp.getId() + "}").andExpect(status().isNoContent());
        Map<String, Object> row = row();
        assertEquals(2, ((Number) row.get("item_count")).intValue());
        assertEquals(lamp.getId(), ((Number) row.get("product_id")).longValue());
        assertNull(row.get("reminded_at"));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM cart_reminders WHERE user_id=? AND ABS(TIMESTAMPDIFF(SECOND,updated_at,UTC_TIMESTAMP(6)))>60",
                Long.class, buyer.getId()), "updated_at is now (UTC)");

        // An earlier reminder is kept when the cart changes; updated_at moves to now.
        jdbc.update("UPDATE cart_reminders SET updated_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 3 DAY),"
                + "reminded_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 2 DAY) WHERE user_id=?", buyer.getId());
        Object reminded = row().get("reminded_at");
        assertNotNull(reminded);
        putReminder("{\"itemCount\":3,\"productId\":null}").andExpect(status().isNoContent());
        row = row();
        assertEquals(3, ((Number) row.get("item_count")).intValue());
        assertNull(row.get("product_id"));
        assertEquals(reminded, row.get("reminded_at"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM cart_reminders WHERE user_id=? AND updated_at>DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 MINUTE)",
                Long.class, buyer.getId()));

        putReminder("{\"itemCount\":0}").andExpect(status().isNoContent());
        assertEquals(0, rows());
        // Nothing to delete is fine too.
        putReminder("{\"itemCount\":0,\"productId\":" + lamp.getId() + "}").andExpect(status().isNoContent());
        assertEquals(0, rows());
    }

    @Test
    void putStoresNoProductForAnUnknownOrUnlistedOne() throws Exception {
        putReminder("{\"itemCount\":1,\"productId\":987654321987}").andExpect(status().isNoContent());
        assertEquals(1, ((Number) row().get("item_count")).intValue());
        assertNull(row().get("product_id"));

        putReminder("{\"itemCount\":1,\"productId\":-5}").andExpect(status().isNoContent());
        assertNull(row().get("product_id"));

        Product hidden = product("E fshehur", ProductStatus.INACTIVE);
        em.flush();
        putReminder("{\"itemCount\":4,\"productId\":" + hidden.getId() + "}").andExpect(status().isNoContent());
        assertEquals(4, ((Number) row().get("item_count")).intValue());
        assertNull(row().get("product_id"));

        putReminder("{\"itemCount\":999,\"productId\":" + chair.getId() + "}").andExpect(status().isNoContent());
        assertEquals(999, ((Number) row().get("item_count")).intValue());
        assertEquals(chair.getId(), ((Number) row().get("product_id")).longValue());
    }

    @Test
    void putValidatesTheBodyAndNeedsASignedInUser() throws Exception {
        putReminder("{\"itemCount\":-1}").andExpect(status().isBadRequest());
        putReminder("{\"itemCount\":1000}").andExpect(status().isBadRequest());
        putReminder("{\"productId\":" + lamp.getId() + "}").andExpect(status().isBadRequest());
        putReminder("{\"itemCount\":\"shumë\"}").andExpect(status().isBadRequest());
        assertEquals(0, rows());

        mockMvc.perform(put("/api/cart/reminder").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemCount\":2}")).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ job

    @Test
    void jobRemindsOnlyAfterTheWaitAndOnlyOnce() {
        reminders.cartChanged(buyer.getId(), 2, lamp.getId());
        job.runOnce();
        assertEquals(0, notices(), "a cart that just changed is left alone");

        age(19, null);
        job.runOnce();
        assertEquals(0, notices(), "not before after-hours (20)");

        age(21, null);
        assertTrue(job.runOnce() >= 1);
        assertEquals(1, notices());
        assertNotNull(row().get("reminded_at"));

        NotificationInbox.Notice notice = inbox.list("all", 0, true).items().stream()
                .filter(n -> n.kind().equals("CART_REMINDER")).findFirst().orElseThrow();
        assertEquals("BUYER", notice.category());
        assertEquals("CART", notice.targetType());
        assertEquals(lamp.getId(), notice.targetId());
        assertEquals("Llambë tavoline", notice.label());
        assertEquals(2, notice.quantity());
        assertFalse(notice.read());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM push_outbox WHERE notification_id=?",
                Long.class, notice.id()));
        assertEquals(1, inbox.list("unread", 0, true).unread());

        Map<String, Object> detail = inbox.open(notice.id());
        assertEquals("Llambë tavoline", detail.get("name"));
        assertEquals(2, detail.get("count"));
        assertEquals(lamp.getId(), detail.get("productId"));

        // Same cart: never a second notice, however long it stays.
        job.runOnce();
        age(24 * 10, 24 * 9);
        job.runOnce();
        assertEquals(1, notices());

        // Another account never sees it.
        User other = newUser();
        when(current.requireCurrentUser()).thenReturn(other);
        when(current.hasPlatformAdminAccess(other)).thenReturn(false);
        assertTrue(inbox.list("all", 0, true).items().isEmpty());
    }

    @Test
    void jobRemindsAgainOnlyAfterACartChangeAndTheMinimumDays() {
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(21, null);
        job.runOnce();
        assertEquals(1, notices());

        // The cart changed after the reminder, but the last reminder is only 2 days old.
        age(21, 24 * 2);
        job.runOnce();
        assertEquals(1, notices(), "min-days-between (7) not reached");

        // 8 days since the reminder, but the cart did not change after it.
        age(24 * 9, 24 * 8);
        job.runOnce();
        assertEquals(1, notices(), "no cart change since the last reminder");

        // Changed after the reminder and 8 days passed: a second notice.
        age(21, 24 * 8);
        job.runOnce();
        assertEquals(2, notices());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM cart_reminders WHERE user_id=? AND reminded_at>DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 MINUTE)",
                Long.class, buyer.getId()));
        job.runOnce();
        assertEquals(2, notices());
    }

    @Test
    void jobSkipsOldCartsAndAccountsThatAreNotActive() {
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(24 * 15, null);
        job.runOnce();
        assertEquals(0, notices(), "carts untouched for more than 14 days are left alone");

        age(21, null);
        buyer.setStatus(UserStatus.BANNED);
        em.flush();
        job.runOnce();
        assertEquals(0, notices(), "a disabled account gets nothing");
        assertNull(row().get("reminded_at"));

        buyer.setStatus(UserStatus.ACTIVE);
        em.flush();
        job.runOnce();
        assertEquals(1, notices());
    }

    @Test
    void noticeWithoutAListedProductOnlyPointsAtTheCart() {
        reminders.cartChanged(buyer.getId(), 3, lamp.getId());
        lamp.setStatus(ProductStatus.INACTIVE);
        em.flush();
        age(21, null);
        job.runOnce();

        NotificationInbox.Notice notice = inbox.list("all", 0, true).items().stream()
                .filter(n -> n.kind().equals("CART_REMINDER")).findFirst().orElseThrow();
        assertEquals(0L, notice.targetId());
        assertEquals("", notice.label());
        assertEquals(3, notice.quantity());
        assertEquals(0L, inbox.open(notice.id()).get("productId"));
    }

    // ------------------------------------------------------------------ push: browsers only

    @Test
    void deviceRegistrationRecordsThePlatform() throws Exception {
        // The released Android app: exactly today's body, no platform.
        String android = UUID.randomUUID().toString();
        String androidTag = UUID.randomUUID().toString();
        registerDevice(deviceBody(android, androidTag, "android-token", 1, null)).andExpect(status().isOk());
        assertEquals("ANDROID", platformOf(android));
        assertEquals(buyer.getId(), jdbc.queryForObject("SELECT user_id FROM push_devices WHERE installation_id=?", Long.class, android));
        assertEquals("android-token", jdbc.queryForObject("SELECT token FROM push_devices WHERE installation_id=?", String.class, android));

        // The web names itself (any case); a later registration without the field keeps WEB.
        String web = UUID.randomUUID().toString();
        String webTag = UUID.randomUUID().toString();
        registerDevice(deviceBody(web, webTag, "web-token", 1, "\"web\"")).andExpect(status().isOk());
        assertEquals("WEB", platformOf(web));
        registerDevice(deviceBody(web, webTag, "web-token-2", 2, null)).andExpect(status().isOk());
        assertEquals("WEB", platformOf(web));
        assertEquals("web-token-2", jdbc.queryForObject("SELECT token FROM push_devices WHERE installation_id=?", String.class, web));

        // null, blank and unknown values change nothing; an unknown JSON field is not refused.
        registerDevice(deviceBody(web, webTag, "web-token-2", 3, "null")).andExpect(status().isOk());
        registerDevice(deviceBody(web, webTag, "web-token-2", 4, "\"  \"")).andExpect(status().isOk());
        registerDevice(deviceBody(web, webTag, "web-token-2", 5, "\"IOS\"")).andExpect(status().isOk());
        assertEquals("WEB", platformOf(web));
        registerDevice(deviceBody(android, androidTag, "android-token", 2, "\"WATCH\"").replace("{", "{\"appVersion\":\"1.13\","))
                .andExpect(status().isOk());
        assertEquals("ANDROID", platformOf(android));
        assertEquals(2L, jdbc.queryForObject("SELECT binding_version FROM push_devices WHERE installation_id=?", Long.class, android));
    }

    @Test
    void cartReminderIsPushedToBrowsersOnlyWhenOffersIsOn() throws Exception {
        jdbc.update("UPDATE push_outbox SET state='DONE' WHERE state='PENDING'");
        FirebasePushSender sender = mock(FirebasePushSender.class);
        when(sender.ready()).thenReturn(true);
        PushDispatcher dispatcher = new PushDispatcher(jdbc, sender, new PushPreferences(jdbc, current, sender), transactions);
        jdbc.update("INSERT INTO push_preferences(user_id,enabled,offers_enabled,favorites_enabled) VALUES(?,TRUE,FALSE,TRUE)", buyer.getId());
        String android = UUID.randomUUID().toString();
        String web = UUID.randomUUID().toString();
        registerDevice(deviceBody(android, UUID.randomUUID().toString(), "android-token", 1, null)).andExpect(status().isOk());
        registerDevice(deviceBody(web, UUID.randomUUID().toString(), "web-token", 1, "\"WEB\"")).andExpect(status().isOk());

        // Offers off: nobody gets it, the in-app notice is written either way.
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(21, null);
        job.runOnce();
        assertEquals(1, notices());
        long first = jdbc.queryForObject("SELECT MAX(id) FROM notification_inbox WHERE recipient_id=? AND kind='CART_REMINDER'",
                Long.class, buyer.getId());
        dispatcher.dispatch();
        verify(sender, never()).send(any(), any());
        assertEquals("DONE", jdbc.queryForObject("SELECT state FROM push_outbox WHERE notification_id=?", String.class, first));

        // Offers on: the browser gets the next reminder, the Android device does not.
        jdbc.update("UPDATE push_preferences SET offers_enabled=TRUE WHERE user_id=?", buyer.getId());
        age(21, 24 * 8);
        job.runOnce();
        assertEquals(2, notices());
        long second = jdbc.queryForObject("SELECT MAX(id) FROM notification_inbox WHERE recipient_id=? AND kind='CART_REMINDER'",
                Long.class, buyer.getId());
        dispatcher.dispatch();

        verify(sender).send(eq("web-token"), argThat(data -> "CART_REMINDER".equals(data.get("kind"))
                && String.valueOf(second).equals(data.get("noticeId"))));
        verify(sender, never()).send(eq("android-token"), any());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM push_deliveries WHERE notification_id=? AND installation_id=?",
                Long.class, second, web));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM push_deliveries WHERE notification_id=? AND installation_id=?",
                Long.class, second, android));
        assertEquals("DONE", jdbc.queryForObject("SELECT state FROM push_outbox WHERE notification_id=?", String.class, second));
    }

    @Test
    void otherKindsStillReachAndroidAndWebDevices() throws Exception {
        jdbc.update("UPDATE push_outbox SET state='DONE' WHERE state='PENDING'");
        FirebasePushSender sender = mock(FirebasePushSender.class);
        when(sender.ready()).thenReturn(true);
        PushDispatcher dispatcher = new PushDispatcher(jdbc, sender, new PushPreferences(jdbc, current, sender), transactions);
        jdbc.update("INSERT INTO push_preferences(user_id,enabled,offers_enabled,favorites_enabled) VALUES(?,TRUE,TRUE,TRUE)", buyer.getId());
        registerDevice(deviceBody(UUID.randomUUID().toString(), UUID.randomUUID().toString(), "android-token", 1, null)).andExpect(status().isOk());
        registerDevice(deviceBody(UUID.randomUUID().toString(), UUID.randomUUID().toString(), "web-token", 1, "\"WEB\"")).andExpect(status().isOk());
        String key = "price:test:" + UUID.randomUUID();
        jdbc.update("INSERT INTO notification_inbox (recipient_id,event_key,kind,category,target_type,target_id,label,amount,previous_amount,created_at) "
                + "VALUES (?,?,'PRICE_DROP','BUYER','PRODUCT',?,'Karrige druri',20.00,25.00,UTC_TIMESTAMP(6))", buyer.getId(), key, chair.getId());
        jdbc.update("INSERT INTO push_outbox(notification_id,available_at) SELECT id,UTC_TIMESTAMP(6) FROM notification_inbox WHERE event_key=?", key);

        dispatcher.dispatch();

        verify(sender).send(eq("android-token"), argThat(data -> "PRICE_DROP".equals(data.get("kind"))));
        verify(sender).send(eq("web-token"), argThat(data -> "PRICE_DROP".equals(data.get("kind"))));
    }

    @Test
    void platformIsWebOrAndroidOrLeftAlone() {
        assertEquals("WEB", PushDevices.platform(" web "));
        assertEquals("ANDROID", PushDevices.platform("Android"));
        assertNull(PushDevices.platform(null));
        assertNull(PushDevices.platform(""));
        assertNull(PushDevices.platform("ios"));
        assertNull(new PushDevices.Registration("i", "s", "t", 1, "g", true).platform());
    }

    private org.springframework.test.web.servlet.ResultActions registerDevice(String body) throws Exception {
        return mockMvc.perform(put("/api/push/devices").with(user(buyer.getEmail()).roles("USER"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** {@code platform} is raw JSON (e.g. {@code "\"WEB\""} or {@code "null"}); null leaves the field out. */
    private String deviceBody(String installation, String tag, String token, long version, String platform) {
        return "{\"installationId\":\"" + installation + "\",\"secret\":\"" + "b".repeat(64) + "\",\"token\":\"" + token
                + "\",\"version\":" + version + ",\"tag\":\"" + tag + "\",\"enabled\":true"
                + (platform == null ? "" : ",\"platform\":" + platform) + "}";
    }

    private String platformOf(String installation) {
        return jdbc.queryForObject("SELECT platform FROM push_devices WHERE installation_id=?", String.class, installation);
    }

    // ------------------------------------------------------------------ X-Omnia-Features

    @Test
    void listAndUnreadCountLeaveCartRemindersOutWithoutTheFeatureHeader() throws Exception {
        reminders.cartChanged(buyer.getId(), 2, lamp.getId());
        age(21, null);
        job.runOnce();
        long notice = jdbc.queryForObject(
                "SELECT id FROM notification_inbox WHERE recipient_id=? AND kind='CART_REMINDER'", Long.class, buyer.getId());

        // The released Android app sends no feature header: nothing listed, nothing counted, no watermark.
        for (String filter : List.of("all", "unread")) {
            mockMvc.perform(get("/api/notifications").param("filter", filter).with(user(buyer.getEmail()).roles("USER")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(0))
                    .andExpect(jsonPath("$.unread").value(0))
                    .andExpect(jsonPath("$.throughId").value(0));
        }
        // Other features only: still hidden.
        mockMvc.perform(get("/api/notifications").header("X-Omnia-Features", "something-else, cart")
                        .with(user(buyer.getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.unread").value(0));

        // With the feature (any case, spaces, among others): listed and counted.
        for (String features : List.of("cart-reminder", " Other ,  CART-Reminder ,x")) {
            for (String filter : List.of("all", "unread")) {
                mockMvc.perform(get("/api/notifications").param("filter", filter).header("X-Omnia-Features", features)
                                .with(user(buyer.getEmail()).roles("USER")))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.items.length()").value(1))
                        .andExpect(jsonPath("$.items[0].id").value(notice))
                        .andExpect(jsonPath("$.items[0].kind").value("CART_REMINDER"))
                        .andExpect(jsonPath("$.items[0].category").value("BUYER"))
                        .andExpect(jsonPath("$.items[0].targetType").value("CART"))
                        .andExpect(jsonPath("$.items[0].targetId").value(lamp.getId()))
                        .andExpect(jsonPath("$.items[0].label").value("Llambë tavoline"))
                        .andExpect(jsonPath("$.items[0].quantity").value(2))
                        .andExpect(jsonPath("$.unread").value(1))
                        .andExpect(jsonPath("$.throughId").value(notice));
            }
        }
    }

    @Test
    void otherNoticesAreListedAndCountedWithOrWithoutTheFeatureHeader() throws Exception {
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(21, null);
        job.runOnce();
        // A price drop of a listed product, for the same buyer.
        jdbc.update("INSERT INTO notification_inbox (recipient_id,event_key,kind,category,target_type,target_id,label,amount,previous_amount,created_at) "
                + "VALUES (?,?,'PRICE_DROP','BUYER','PRODUCT',?,'Karrige druri',20.00,25.00,UTC_TIMESTAMP(6))",
                buyer.getId(), "price:test:" + UUID.randomUUID(), chair.getId());

        mockMvc.perform(get("/api/notifications").with(user(buyer.getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("PRICE_DROP"))
                .andExpect(jsonPath("$.unread").value(1));
        mockMvc.perform(get("/api/notifications").header("X-Omnia-Features", "cart-reminder")
                        .with(user(buyer.getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.unread").value(2));
    }

    @Test
    void featureHeaderIsACommaSeparatedCaseInsensitiveList() {
        assertTrue(NotificationInbox.showsCart("cart-reminder"));
        assertTrue(NotificationInbox.showsCart("a,  Cart-Reminder ,b"));
        assertFalse(NotificationInbox.showsCart(null));
        assertFalse(NotificationInbox.showsCart(""));
        assertFalse(NotificationInbox.showsCart("cart-reminder-2,cart"));
        assertFalse(NotificationInbox.showsCart("cart reminder"));
    }

    // ------------------------------------------------------------------ server cart (Android)

    @Test
    void serverCartWritesTheReminderOnEveryChange() {
        signIn();
        CartResponse cart = cartService.addToCart(AddToCartRequest.builder().productId(lamp.getId()).quantity(1).build());
        assertEquals(1, ((Number) row().get("item_count")).intValue());
        assertEquals(lamp.getId(), ((Number) row().get("product_id")).longValue());
        long lampLine = cart.getItems().get(0).getId();

        cartService.addToCart(AddToCartRequest.builder().productId(chair.getId()).quantity(2).build());
        assertEquals(2, ((Number) row().get("item_count")).intValue(), "lines, not pieces");
        assertEquals(lamp.getId(), ((Number) row().get("product_id")).longValue(), "the first line");

        // A quantity change counts as a cart change: updated_at moves to now, reminded_at stays.
        jdbc.update("UPDATE cart_reminders SET updated_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 3 DAY),"
                + "reminded_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 2 DAY) WHERE user_id=?", buyer.getId());
        UpdateCartItemRequest update = new UpdateCartItemRequest();
        update.setQuantity(3);
        cartService.updateItem(lampLine, update);
        assertEquals(2, ((Number) row().get("item_count")).intValue());
        assertNotNull(row().get("reminded_at"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM cart_reminders WHERE user_id=? AND updated_at>DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 MINUTE)",
                Long.class, buyer.getId()));

        cartService.removeItem(lampLine);
        assertEquals(1, ((Number) row().get("item_count")).intValue());
        assertEquals(chair.getId(), ((Number) row().get("product_id")).longValue());

        cartService.clearCart();
        assertEquals(0, rows());
    }

    @Test
    void removingTheLastLineOfTheServerCartDeletesTheReminder() {
        signIn();
        CartResponse cart = cartService.addToCart(AddToCartRequest.builder().productId(lamp.getId()).quantity(1).build());
        assertEquals(1, rows());
        cartService.removeItem(cart.getItems().get(0).getId());
        assertEquals(0, rows());
    }

    // ------------------------------------------------------------------ orders

    @Test
    void checkoutDeletesTheReminderSoTheJobSendsNothing() {
        signIn();
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(21, null);

        checkoutService.checkout(orderRequest());

        assertEquals(0, rows());
        job.runOnce();
        assertEquals(0, notices(), "no reminder after an order");
    }

    @Test
    void checkoutWithAnotherPaymentMethodDeletesTheReminderToo() {
        // PayPal and POK (card) checkouts create their orders through this same call.
        signIn();
        reminders.cartChanged(buyer.getId(), 2, lamp.getId());
        age(21, null);

        checkoutService.checkout(orderRequest(), PaymentMethod.PAYPAL);

        assertEquals(0, rows());
        job.runOnce();
        assertEquals(0, notices());
    }

    @Test
    void directOrderDeletesTheReminder() {
        signIn();
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        age(21, null);

        orderService.createOrder(orderRequest());

        assertEquals(0, rows());
        job.runOnce();
        assertEquals(0, notices());
    }

    @Test
    void aFailedCheckoutKeepsTheReminder() {
        signIn();
        reminders.cartChanged(buyer.getId(), 1, lamp.getId());
        CreateOrderRequest tooMany = orderRequest();
        tooMany.getItems().get(0).setQuantity(500);

        assertThrows(RuntimeException.class, () -> checkoutService.checkout(tooMany));
        assertEquals(1, rows());
    }

    // ------------------------------------------------------------------ helpers

    private org.springframework.test.web.servlet.ResultActions putReminder(String body) throws Exception {
        return mockMvc.perform(put("/api/cart/reminder").with(user(buyer.getEmail()).roles("USER"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                buyer.getEmail(), null, AuthorityUtils.createAuthorityList("ROLE_USER")));
    }

    private CreateOrderRequest orderRequest() {
        return CreateOrderRequest.builder().shippingName("Ana Buyer").shippingEmail(buyer.getEmail())
                .shippingPhone("+355690000000").shippingAddress("Rruga e Durrësit 1, Tiranë")
                .items(new java.util.ArrayList<>(List.of(
                        CreateOrderItemRequest.builder().productId(lamp.getId()).quantity(1).build())))
                .build();
    }

    /** Moves the cart change (and optionally the last reminder) into the past, in hours. */
    private void age(int updatedHoursAgo, Integer remindedHoursAgo) {
        jdbc.update("UPDATE cart_reminders SET updated_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL ? HOUR) WHERE user_id=?",
                updatedHoursAgo, buyer.getId());
        if (remindedHoursAgo != null) {
            jdbc.update("UPDATE cart_reminders SET reminded_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL ? HOUR) WHERE user_id=?",
                    remindedHoursAgo, buyer.getId());
        }
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM cart_reminders WHERE user_id=?", Integer.class, buyer.getId());
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("SELECT * FROM cart_reminders WHERE user_id=?", buyer.getId());
    }

    private int notices() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_inbox WHERE recipient_id=? AND kind='CART_REMINDER'",
                Integer.class, buyer.getId());
    }

    private Role role(String name) {
        return em.createQuery("select r from Role r where r.name=:n", Role.class)
                .setParameter("n", name).getResultList().stream().findFirst().orElseGet(() -> {
                    Role r = Role.builder().name(name).build();
                    em.persist(r);
                    return r;
                });
    }

    private User newUser() {
        String id = "cr" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        User u = User.builder().role(role("USER")).username(id).email(id + "@example.test")
                .firstName("Blerës").passwordHash("unused").emailVerified(true).status(UserStatus.ACTIVE).build();
        em.persist(u);
        return u;
    }

    private Product product(String name, ProductStatus status) {
        Product p = Product.builder().organization(seller).category(category).name(name)
                .price(new BigDecimal("25.00")).stock(10).status(status).build();
        em.persist(p);
        return p;
    }
}
