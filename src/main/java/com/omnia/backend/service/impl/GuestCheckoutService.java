package com.omnia.backend.service.impl;

import com.omnia.backend.catalog.AlbanianMobile;
import com.omnia.backend.common.exception.ConflictException;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.common.exception.TooManyRequestsException;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.request.GuestCheckoutRequest;
import com.omnia.backend.dto.response.CheckoutResponse;
import com.omnia.backend.dto.response.OrderResponse;
import com.omnia.backend.entity.CheckoutGroup;
import com.omnia.backend.mapper.OrderMapper;
import com.omnia.backend.repository.CheckoutGroupRepository;
import com.omnia.backend.repository.OrderItemRepository;
import com.omnia.backend.repository.OrderRepository;
import com.omnia.backend.repository.PaymentRepository;
import com.omnia.backend.security.throttle.RateLimiter;
import com.omnia.backend.service.interfaces.CheckoutService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;

/**
 * Orders without an account, cash on delivery only. Prices, stock and shipping are the normal checkout's;
 * this class adds what an account otherwise gives: a real-looking phone number, limits, and a private
 * reference to read the order back with.
 */
@Service
public class GuestCheckoutService {

    static final int PER_PHONE_A_DAY = 3;
    static final int PER_IP_AN_HOUR = 5;
    private static final Duration IP_WINDOW = Duration.ofHours(1);

    private final CheckoutService checkout;
    private final CheckoutGroupRepository groups;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final PaymentRepository payments;
    private final RateLimiter limiter;
    private final TransactionTemplate tx;
    private final boolean enabled;

    public GuestCheckoutService(CheckoutService checkout, CheckoutGroupRepository groups, OrderRepository orders,
                                OrderItemRepository items, PaymentRepository payments, RateLimiter limiter,
                                TransactionTemplate tx,
                                @Value("${omnia.guest-checkout.enabled:true}") boolean enabled) {
        this.checkout = checkout;
        this.groups = groups;
        this.orders = orders;
        this.items = items;
        this.payments = payments;
        this.limiter = limiter;
        this.tx = tx;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * One guest order at a time, so two requests cannot both pass a limit (the backend is one instance).
     * Not transactional itself: the checkout must be committed before the next request counts.
     */
    public synchronized CheckoutResponse place(GuestCheckoutRequest request, String ip) {
        CheckoutResponse earlier = tx.execute(s -> groups.findByGuestRequestKey(request.requestKey())
                .map(this::read).orElse(null));
        if (earlier != null) return earlier;
        if (!enabled) throw new ConflictException("Guest checkout is off. Sign in to order.");

        String phone = AlbanianMobile.normalize(request.phone());
        if (phone == null) throw new IllegalArgumentException("Enter an Albanian mobile number (067, 068 or 069).");
        String ipKey = "guest-order:" + ip;
        if (groups.countRecentByGuestPhone(phone) >= PER_PHONE_A_DAY || limiter.count(ipKey, IP_WINDOW) >= PER_IP_AN_HOUR)
            throw new TooManyRequestsException("Too many orders without an account. Try again later or sign in.");

        String email = request.email() == null || request.email().isBlank() ? null : request.email().trim();
        CheckoutResponse placed = checkout.guestCheckout(CreateOrderRequest.builder()
                .shippingName(request.name().trim())
                .shippingPhone(phone)
                .shippingEmail(email)
                .shippingAddress(request.address().trim())
                .shippingCity(request.city().trim())
                .deliveryZone(request.deliveryZone())
                .orderNotes(request.orderNotes())
                .deliveryMethod(request.deliveryMethod())
                .expectedExpressSurcharge(request.expectedExpressSurcharge())
                .shippingLatitude(request.shippingLatitude())
                .shippingLongitude(request.shippingLongitude())
                .items(request.items())
                .build(), phone, request.requestKey());
        limiter.tryAcquire(ipKey, PER_IP_AN_HOUR, IP_WINDOW);
        return withoutContact(placed);
    }

    /** A guest checkout by its random reference; an account's checkout is never found here. */
    public CheckoutResponse find(String reference) {
        CheckoutResponse found = tx.execute(s -> groups.findByCheckoutReference(reference)
                .filter(g -> g.getUser() == null).map(this::read).orElse(null));
        if (found == null) throw new ResourceNotFoundException("Order not found");
        return found;
    }

    private CheckoutResponse read(CheckoutGroup group) {
        List<OrderResponse> list = orders.findByCheckoutGroupIdOrderByCheckoutSequence(group.getId()).stream()
                .map(o -> OrderMapper.toResponse(o, items.findByOrderId(o.getId()),
                        payments.findByOrderId(o.getId()).orElse(null)))
                .toList();
        return withoutContact(CheckoutResponse.builder()
                .checkoutReference(group.getCheckoutReference())
                .orderCount(group.getOrderCount())
                .subtotalAmount(group.getSubtotalAmount())
                .shippingFee(group.getShippingFee())
                .discountAmount(group.getDiscountAmount())
                .totalAmount(group.getTotalAmount())
                .createdAt(group.getCreatedAt())
                .orders(list)
                .build());
    }

    /** Whoever holds the link sees the order, not where the buyer lives: only the phone's last digits stay. */
    private static CheckoutResponse withoutContact(CheckoutResponse response) {
        for (OrderResponse order : response.getOrders()) {
            String phone = order.getShippingPhone();
            order.setShippingPhone(phone == null || phone.length() < 3 ? null : "••• " + phone.substring(phone.length() - 3));
            order.setShippingEmail(null);
            order.setShippingAddress(null);
            order.setOrderNotes(null);
        }
        return response;
    }
}
