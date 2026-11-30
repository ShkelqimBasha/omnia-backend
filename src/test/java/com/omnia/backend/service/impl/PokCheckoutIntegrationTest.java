package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.response.CheckoutResponse;
import com.omnia.backend.entity.CheckoutGroup;
import com.omnia.backend.entity.Order;
import com.omnia.backend.entity.Payment;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.enums.PaymentMethod;
import com.omnia.backend.enums.PaymentStatus;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.integration.AbstractIntegrationTest;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.service.interfaces.CheckoutService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Transactional
class PokCheckoutIntegrationTest extends AbstractIntegrationTest {
    private static final String POK_ORDER = "6f1c2a7e-3b4d-4c8e-9f10-2a3b4c5d6e7f";
    private static final String SECRET = "whsec_integration";

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager manager;
    @Autowired PayPalOrderGuard guard;
    @Autowired PayPalRecoveryTransitions transitions;
    @Autowired SellerPayoutAdjustments adjustments;

    private final ObjectMapper json = new ObjectMapper();
    private PokCheckoutService service;
    private PokGateway gateway;
    private CurrentUserService current;
    private CheckoutService checkout;
    private User user;
    private CheckoutGroup group;
    private Order order;
    private String key;
    private String checkoutId;

    @BeforeEach
    void setup() throws Exception {
        gateway = mock(PokGateway.class);
        current = mock(CurrentUserService.class);
        checkout = mock(CheckoutService.class);
        when(gateway.ready()).thenReturn(true);
        when(gateway.environment()).thenReturn(PokGateway.STAGING);
        when(gateway.webhookSecret()).thenReturn(SECRET);
        var roles = em.createQuery("select r from Role r where r.name='USER'", Role.class).getResultList();
        Role role = roles.isEmpty() ? Role.builder().name("USER").build() : roles.get(0);
        if (roles.isEmpty()) em.persist(role);
        String name = "pok" + UUID.randomUUID().toString().replace("-", "");
        user = User.builder().username(name).email(name + "@example.test").passwordHash("unused").firstName("Test")
                .role(role).status(UserStatus.ACTIVE).build();
        em.persist(user);
        group = CheckoutGroup.builder().user(user).totalAmount(new BigDecimal("39.50")).orderCount(1).build();
        em.persist(group);
        order = Order.builder().user(user).checkoutGroup(group).status(OrderStatus.PENDING).totalAmount(new BigDecimal("39.50")).build();
        em.persist(order);
        em.persist(Payment.builder().order(order).method(PaymentMethod.CASH_ON_DELIVERY).status(PaymentStatus.PENDING).build());
        em.flush();
        when(current.requireCurrentUser()).thenReturn(user);
        when(checkout.checkout(any(), any())).thenReturn(CheckoutResponse.builder()
                .checkoutReference(group.getCheckoutReference()).totalAmount(new BigDecimal("39.50")).build());
        when(gateway.createOrder(anyString(), any(), eq("EUR"), anyString())).thenAnswer(inv -> {
            checkoutId = inv.getArgument(0);
            return json.readTree("{\"id\":\"" + POK_ORDER + "\"}");
        });
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("created", "39.5", "0", "0"));
        service = new PokCheckoutService(jdbc, current, checkout, transitions, gateway, json, em, manager, adjustments);
        key = UUID.randomUUID().toString();
    }

    private CreateOrderRequest request() {
        return CreateOrderRequest.builder().items(List.of()).build();
    }

    private JsonNode pok(String status, String amount, String captured, String refundable) throws Exception {
        return json.readTree("{\"id\":\"" + POK_ORDER + "\",\"status\":\"" + status + "\",\"amount\":" + amount
                + ",\"finalAmount\":" + amount + ",\"currencyCode\":\"EUR\",\"merchantCustomReference\":\"" + checkoutId
                + "\",\"capturedAmount\":" + captured + ",\"refundableAmount\":" + refundable
                + ",\"transactionId\":\"0b7d9e2a-5c3f-4a1e-8d6b-2f4c6e8a0b13\",\"card\":{\"brand\":\"visa\",\"hiddenNumber\":\"**** 1111\"}}");
    }

    private String payment() {
        return jdbc.queryForObject("SELECT status FROM payments WHERE order_id=?", String.class, order.getId());
    }

    @Test
    void retryReservesOnceAndUnpaidOrdersCannotBeProcessed() {
        var first = service.create(key, request());
        var second = service.create(key, request());
        assertEquals(first.id(), second.id());
        assertEquals("PENDING", first.state());
        assertEquals(POK_ORDER, first.pokOrderId());
        verify(checkout, times(1)).checkout(any(), eq(PaymentMethod.CARD));
        verify(gateway, times(1)).createOrder(anyString(), any(), eq("EUR"), anyString());
        assertEquals("CARD", jdbc.queryForObject("SELECT method FROM payments WHERE order_id=?", String.class, order.getId()));
        assertThrows(IllegalArgumentException.class, () -> guard.check(order, false));
        assertThrows(IllegalArgumentException.class, () -> guard.check(order, true));
    }

    @Test
    void secondOpenCardCheckoutIsRefused() {
        service.create(key, request());
        assertThrows(IllegalArgumentException.class, () -> service.create(UUID.randomUUID().toString(), request()));
    }

    @Test
    void paidOrderSettlesOnceAndCanThenBeProcessed() throws Exception {
        var first = service.create(key, request());
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("paid", "39.5", "39.5", "39.5"));
        var paid = service.sync(first.id());
        assertEquals("PAID", paid.state());
        assertNull(paid.pokOrderId());
        assertEquals("visa", paid.cardBrand());
        assertEquals("1111", paid.cardLast4());
        assertEquals("PAID", service.sync(first.id()).state());
        assertEquals("SUCCESS", payment());
        guard.check(order, false);
        assertThrows(IllegalArgumentException.class, () -> guard.check(order, true));
    }

    @Test
    void unpaidCheckoutIsCancelledAtPokThenLocally() throws Exception {
        var first = service.create(key, request());
        assertEquals("PENDING", service.sync(first.id()).state());
        assertEquals("ABANDONED", service.abandon(first.id()).state());
        verify(gateway, times(1)).cancel(eq(POK_ORDER), anyString());
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order.getId()));
        assertEquals("FAILED", payment());
        assertEquals("ABANDONED", service.abandon(first.id()).state());
    }

    @Test
    void paidCheckoutIsNeverCancelled() throws Exception {
        var first = service.create(key, request());
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("paid", "39.5", "39.5", "39.5"));
        assertEquals("PAID", service.abandon(first.id()).state());
        verify(gateway, never()).cancel(anyString(), anyString());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order.getId()));
        assertEquals("SUCCESS", payment());
    }

    @Test
    void wrongAmountGoesToReviewWithoutPaying() throws Exception {
        var first = service.create(key, request());
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("paid", "1", "1", "1"));
        assertEquals("REVIEW", service.sync(first.id()).state());
        assertEquals("PENDING", payment());
    }

    @Test
    void fullRefundMarksPaymentsRefunded() throws Exception {
        var first = service.create(key, request());
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("paid", "39.5", "39.5", "39.5"));
        service.sync(first.id());
        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("refunded", "39.5", "39.5", "0"));
        assertEquals("REFUNDED", service.sync(first.id()).state());
        assertEquals("REFUNDED", payment());
    }

    @Test
    void anotherBuyerCannotReadOrCancel() {
        var first = service.create(key, request());
        User other = User.builder().id(user.getId() + 100000).status(UserStatus.ACTIVE).build();
        when(current.requireCurrentUser()).thenReturn(other);
        assertThrows(AccessDeniedException.class, () -> service.sync(first.id()));
        verify(gateway, never()).cancel(anyString(), anyString());
    }

    @Test
    void webhookNeedsAValidSignatureAndIsHandledOnce() throws Exception {
        service.create(key, request());
        String body = "{\"id\":\"evt-1\",\"type\":\"order.paid\",\"data\":{\"order\":{\"id\":\"" + POK_ORDER + "\"}}}";
        assertThrows(AccessDeniedException.class, () -> service.webhook(body, "t=1,v1=" + "0".repeat(64), "evt-1"));
        assertEquals("PENDING", payment());

        when(gateway.status(POK_ORDER)).thenAnswer(inv -> pok("paid", "39.5", "39.5", "39.5"));
        long now = System.currentTimeMillis() / 1000;
        String signature = "t=" + now + ",v1=" + PokRules.hmac(SECRET, now + "." + body);
        service.webhook(body, signature, "evt-1");
        service.webhook(body, signature, "evt-1");
        assertEquals("SUCCESS", payment());
        // The repeat (same event ID) did not even ask POK again.
        verify(gateway, times(1)).status(POK_ORDER);
    }
}
