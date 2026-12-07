package com.omnia.backend.delivery;

import com.omnia.backend.entity.CheckoutGroup;
import com.omnia.backend.entity.Order;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Payment;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.enums.PaymentMethod;
import com.omnia.backend.enums.PaymentStatus;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.integration.AbstractIntegrationTest;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.service.interfaces.OrderService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Courier flow on a real database: add, assign, pick up, deliver with cash, and who may do what. */
@Transactional
class CourierFlowIntegrationTest extends AbstractIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired OrderService orders;
    @Autowired com.omnia.backend.service.impl.NotificationWriter notifications;

    private CurrentUserService current;
    private OrganizationAccessService access;
    private CourierService service;
    private User admin;
    private User courierUser;
    private User buyer;
    private Organization shop;
    private Organization otherShop;
    private Order order;

    private User user(String prefix, String role) {
        var roles = em.createQuery("select r from Role r where r.name=:n", Role.class).setParameter("n", role).getResultList();
        Role r = roles.isEmpty() ? Role.builder().name(role).build() : roles.get(0);
        if (roles.isEmpty()) em.persist(r);
        String name = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        User u = User.builder().username(name).email(name + "@example.test").passwordHash("unused").firstName(prefix)
                .role(r).status(UserStatus.ACTIVE).emailVerified(true).build();
        em.persist(u);
        return u;
    }

    private Organization shop(String name) {
        Organization o = Organization.builder().name(name).slug(name + UUID.randomUUID().toString().substring(0, 8))
                .status(OrganizationStatus.ACTIVE).build();
        em.persist(o);
        return o;
    }

    private void signedIn(User u) {
        when(current.requireCurrentUser()).thenReturn(u);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(u.getEmail(), null, AuthorityUtils.NO_AUTHORITIES));
    }

    @BeforeEach
    void setUp() {
        current = mock(CurrentUserService.class);
        access = mock(OrganizationAccessService.class);
        service = new CourierService(jdbc, current, access, orders);
        service.setNotifications(notifications);
        admin = user("admin", "SUPER_ADMIN");
        courierUser = user("korrier", "USER");
        buyer = user("bleres", "USER");
        shop = shop("dyqani");
        otherShop = shop("tjeter");
        when(current.hasPlatformAdminAccess(any())).thenAnswer(inv -> inv.getArgument(0) == admin);
        CheckoutGroup group = CheckoutGroup.builder().user(buyer).totalAmount(new BigDecimal("39.50")).orderCount(1).build();
        em.persist(group);
        order = Order.builder().user(buyer).checkoutGroup(group).organization(shop).organizationName(shop.getName())
                .status(OrderStatus.CONFIRMED).totalAmount(new BigDecimal("39.50")).shippingName("Ana")
                .shippingPhone("+355690000000").shippingAddress("Rruga e Kavajës, Tiranë").build();
        em.persist(order);
        em.persist(Payment.builder().order(order).method(PaymentMethod.CASH_ON_DELIVERY).status(PaymentStatus.PENDING).build());
        em.flush();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void omniaCourierPicksUpAndDeliversWithCash() {
        signedIn(admin);
        var courier = service.addOmniaCourier(courierUser.getEmail());
        assertEquals(1, service.omniaCouriers().size());
        var assigned = service.assignAsAdmin(order.getId(), courier.id());
        assertEquals("ASSIGNED", assigned.status());

        signedIn(courierUser);
        assertTrue(service.isCourier(courierUser.getId()));
        var mine = service.myDeliveries();
        assertEquals(1, mine.size());
        assertEquals(0, new BigDecimal("39.50").compareTo(mine.get(0).cashToCollect()));
        assertEquals("Rruga e Kavajës, Tiranë", mine.get(0).address());

        // Delivering before picking up is refused.
        assertThrows(IllegalArgumentException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("DELIVERED", null, new BigDecimal("39.50"))));

        var picked = service.update(order.getId(), new CourierService.StatusRequest("PICKED_UP", null, null));
        assertEquals("SHIPPED", picked.orderStatus());
        // Cash on delivery needs the amount collected.
        assertThrows(IllegalArgumentException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("DELIVERED", null, null)));
        var delivered = service.update(order.getId(), new CourierService.StatusRequest("DELIVERED", null, new BigDecimal("39.50")));
        assertEquals("DELIVERED", delivered.orderStatus());
        assertEquals("SUCCESS", jdbc.queryForObject("SELECT status FROM payments WHERE order_id=?", String.class, order.getId()));
        assertEquals(0, new BigDecimal("39.50").compareTo(delivered.cashCollected()));
        // The order history shows the courier's steps.
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id=?", Integer.class, order.getId()));
    }

    @Test
    void courierIsNotifiedBuyerSeesThemAndCashIsHandedOver() {
        jdbc.update("UPDATE users SET phone='+355691112233' WHERE id=?", courierUser.getId());
        signedIn(admin);
        var courier = service.addOmniaCourier(courierUser.getEmail());
        service.assignAsAdmin(order.getId(), courier.id());
        // One notice for the courier, pointing at the delivery; assigning the same courier again adds none.
        service.assignAsAdmin(order.getId(), courier.id());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_inbox WHERE recipient_id=? AND kind='COURIER_ASSIGNED' AND target_type='DELIVERY' AND target_id=?",
                Integer.class, courierUser.getId(), order.getId()));

        signedIn(buyer);
        var assigned = service.forBuyer(order.getId());
        assertEquals("ASSIGNED", assigned.status());
        assertEquals(null, assigned.courierPhone(), "no phone before the parcel is on its way");

        signedIn(courierUser);
        service.update(order.getId(), new CourierService.StatusRequest("PICKED_UP", null, null));
        signedIn(buyer);
        assertEquals("+355691112233", service.forBuyer(order.getId()).courierPhone());
        signedIn(courierUser);
        service.update(order.getId(), new CourierService.StatusRequest("DELIVERED", null, new BigDecimal("39.50")));
        assertEquals(0, new BigDecimal("39.50").compareTo(service.myCash().balance()));

        signedIn(admin);
        assertEquals(0, new BigDecimal("39.50").compareTo(service.omniaCouriers().get(0).balance()));
        var after = service.handoverToOmnia(courier.id(), new CourierService.HandoverRequest(new BigDecimal("20.00"), "Arka"));
        assertEquals(0, new BigDecimal("19.50").compareTo(after.balance()));
        assertEquals(0, new BigDecimal("20.00").compareTo(after.handedOver()));
        assertThrows(IllegalArgumentException.class, () -> service.handoverToOmnia(courier.id(),
                new CourierService.HandoverRequest(new BigDecimal("30.00"), null)), "more than they hold");
        assertThrows(IllegalArgumentException.class, () -> service.handoverToOmnia(courier.id(),
                new CourierService.HandoverRequest(BigDecimal.ZERO, null)));

        // Another buyer sees nothing about this order.
        User stranger = user("tjeter", "USER");
        signedIn(stranger);
        assertEquals(null, service.forBuyer(order.getId()));
    }

    @Test
    void failedDeliveryNeedsAReasonAndCanBeRetried() {
        signedIn(admin);
        var courier = service.addOmniaCourier(courierUser.getUsername());
        service.assignAsAdmin(order.getId(), courier.id());
        signedIn(courierUser);
        service.update(order.getId(), new CourierService.StatusRequest("PICKED_UP", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("FAILED", " ", null)));
        var failed = service.update(order.getId(), new CourierService.StatusRequest("FAILED", "Nuk ishte në shtëpi", null));
        assertEquals("Nuk ishte në shtëpi", failed.failureReason());
        assertEquals("ON_THE_WAY", service.update(order.getId(), new CourierService.StatusRequest("ON_THE_WAY", null, null)).status());
        // A courier carrying a parcel cannot be removed.
        signedIn(admin);
        assertThrows(IllegalArgumentException.class, () -> service.removeOmniaCourier(courier.id()));
    }

    @Test
    void aFailedDeliveryCanBeReturnedToTheShopWhichCancelsTheOrder() {
        signedIn(admin);
        var courier = service.addOmniaCourier(courierUser.getUsername());
        service.assignAsAdmin(order.getId(), courier.id());
        signedIn(courierUser);
        service.update(order.getId(), new CourierService.StatusRequest("PICKED_UP", null, null));
        // Returning is only for a parcel that could not be delivered.
        assertThrows(IllegalArgumentException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("RETURNED", null, null)));
        service.update(order.getId(), new CourierService.StatusRequest("FAILED", "Nuk e donte", null));
        var returned = service.update(order.getId(), new CourierService.StatusRequest("RETURNED", null, null));
        assertEquals("RETURNED", returned.status());
        assertEquals("CANCELLED", returned.orderStatus());
        assertEquals("Nuk e donte", returned.failureReason());
        // Closed: no further step, and the courier no longer carries it.
        assertThrows(IllegalArgumentException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("ON_THE_WAY", null, null)));
        signedIn(admin);
        service.removeOmniaCourier(courier.id());
    }

    @Test
    void shopAssignsOnlyItsOwnOrdersToItsOwnCouriers() {
        signedIn(admin);
        var omnia = service.addOmniaCourier(courierUser.getEmail());
        var shopCourier = service.addShopCourier(shop.getId(), courierUser.getEmail());
        var otherCourier = service.addShopCourier(otherShop.getId(), buyer.getEmail());

        User owner = user("pronar", "USER");
        signedIn(owner);
        assertEquals("ASSIGNED", service.assignAsShop(shop.getId(), order.getId(), shopCourier.id()).status());
        assertThrows(AccessDeniedException.class, () -> service.assignAsShop(shop.getId(), order.getId(), omnia.id()));
        assertThrows(AccessDeniedException.class, () -> service.assignAsShop(shop.getId(), order.getId(), otherCourier.id()));
        assertThrows(RuntimeException.class, () -> service.assignAsShop(otherShop.getId(), order.getId(), otherCourier.id()));

        // Without the right to manage orders, nothing.
        doThrow(new AccessDeniedException("no")).when(access).requireCanManageOrders(anyLong());
        assertThrows(AccessDeniedException.class, () -> service.assignAsShop(shop.getId(), order.getId(), shopCourier.id()));
    }

    @Test
    void unconfirmedOrdersCannotBeAssignedAndOthersSeeNothing() {
        jdbc.update("UPDATE orders SET status='PENDING' WHERE id=?", order.getId());
        signedIn(admin);
        var courier = service.addOmniaCourier(courierUser.getEmail());
        assertThrows(IllegalArgumentException.class, () -> service.assignAsAdmin(order.getId(), courier.id()));

        jdbc.update("UPDATE orders SET status='CONFIRMED' WHERE id=?", order.getId());
        service.assignAsAdmin(order.getId(), courier.id());
        signedIn(buyer);
        assertFalse(service.isCourier(buyer.getId()));
        assertTrue(service.myDeliveries().isEmpty());
        assertThrows(RuntimeException.class, () -> service.update(order.getId(),
                new CourierService.StatusRequest("PICKED_UP", null, null)));
        assertThrows(AccessDeniedException.class, () -> service.addOmniaCourier(buyer.getEmail()));
    }
}
