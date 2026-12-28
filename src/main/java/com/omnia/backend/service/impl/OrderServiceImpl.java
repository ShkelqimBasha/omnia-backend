package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.request.CreateOrderItemRequest;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.response.OrderResponse;
import com.omnia.backend.dto.response.OrderStatusHistoryResponse;
import com.omnia.backend.entity.Order;
import com.omnia.backend.entity.OrderItem;
import com.omnia.backend.entity.OrderStatusHistory;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.User;
import com.omnia.backend.entity.Payment;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.enums.PaymentMethod;
import com.omnia.backend.enums.PaymentStatus;
import com.omnia.backend.mapper.OrderMapper;
import com.omnia.backend.repository.OrderItemRepository;
import com.omnia.backend.repository.OrderRepository;
import com.omnia.backend.repository.OrderStatusHistoryRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.repository.PaymentRepository;
import com.omnia.backend.service.interfaces.OrderService;
import com.omnia.backend.security.service.OrganizationAccessService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.omnia.backend.event.OrderStatusChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.omnia.backend.entity.Coupon;
import com.omnia.backend.entity.OrderCoupon;
import com.omnia.backend.enums.CouponStatus;
import com.omnia.backend.enums.DiscountType;
import com.omnia.backend.repository.CouponRepository;
import com.omnia.backend.repository.OrderCouponRepository;

import java.time.LocalDateTime;

import java.math.RoundingMode;
import java.util.Locale;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class OrderServiceImpl implements OrderService {
    @org.springframework.beans.factory.annotation.Autowired
    private NotificationWriter notificationWriter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CartReminders cartReminders;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExchangeRates exchangeRates;


    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository
            orderStatusHistoryRepository;
    private final CouponRepository couponRepository;
    private final OrderCouponRepository
            orderCouponRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PayPalOrderGuard payPalOrderGuard;

    private final PaymentRepository paymentRepository;
    private final OrganizationAccessService organizationAccessService;
    private final ApplicationEventPublisher eventPublisher;

    public OrderServiceImpl(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository
                    orderStatusHistoryRepository,
            CouponRepository couponRepository,
            OrderCouponRepository
                    orderCouponRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            UserRepository userRepository,
            PaymentRepository paymentRepository,
            OrganizationAccessService organizationAccessService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.orderStatusHistoryRepository =
                orderStatusHistoryRepository;
        this.couponRepository = couponRepository;
        this.orderCouponRepository =
                orderCouponRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.paymentRepository = paymentRepository;
        this.organizationAccessService = organizationAccessService;
        this.eventPublisher = eventPublisher;
    }

    @Override
    @Transactional
    public OrderResponse createOrder(CreateOrderRequest request) {
        if (request.getDeliveryMethod() == com.omnia.backend.enums.DeliveryMethod.EXPRESS_24H
                || request.getShippingLatitude() != null || request.getShippingLongitude() != null)
            throw new IllegalArgumentException("Use checkout for express delivery or mapped addresses");

        User user = getCurrentUser();

        String couponCode = request.getCouponCode() == null
                ? null
                : request.getCouponCode()
                .trim()
                .toUpperCase(Locale.ROOT);

        if (couponCode != null && couponCode.isEmpty()) {
            couponCode = null;
        }
        Coupon appliedCoupon =
                findCouponForCheckout(
                        couponCode
                );



        com.omnia.backend.enums.DeliveryZone deliveryZone = DeliveryZones.resolve(request);
        BigDecimal lekRate = ExchangeRates.lekRate(exchangeRates);
        BigDecimal subtotalLek = BigDecimal.ZERO;
        BigDecimal totalAmount = BigDecimal.ZERO;
        List<OrderItem> orderItems = new ArrayList<>();

        Order order = Order.builder()
                .user(user)
                .addressId(request.getAddressId())
                .shippingName(request.getShippingName().trim())
                .shippingEmail(
                        request.getShippingEmail()
                                .trim()
                                .toLowerCase(java.util.Locale.ROOT)
                )
                .shippingPhone(request.getShippingPhone().trim())
                .shippingAddress(DeliveryZones.addressLine(request))
                .orderNotes(request.getOrderNotes() == null ? null : request.getOrderNotes().trim())
                .totalAmount(BigDecimal.ZERO)
                .subtotalAmount(BigDecimal.ZERO)
                .shippingFee(BigDecimal.ZERO)
                .discountAmount(BigDecimal.ZERO)
                .couponCode(couponCode)
                .lekRate(lekRate)
                .status(OrderStatus.PENDING)
                .build();


        Order savedOrder = orderRepository.save(order);
        recordOrderStatusChange(
                savedOrder,
                null,
                OrderStatus.PENDING,
                user
        );


        for (CreateOrderItemRequest itemRequest : request.getItems()) {

            Product product = productRepository
                    .findByIdForUpdate(itemRequest.getProductId())
                    .orElseThrow(() ->
                            new ResourceNotFoundException(
                                    "Product not found"
                            )
                    );
            com.omnia.backend.catalog.PurchaseGuard.requireListed(product);

            int requestedQuantity = itemRequest.getQuantity();
            // Checks and takes stock per size, or on the product when it has no sizes.
            com.omnia.backend.entity.ProductVariant size =
                    com.omnia.backend.catalog.SizeStock.reserve(
                            product,
                            itemRequest.getVariantId(),
                            requestedQuantity
                    );

            BigDecimal unitPrice = com.omnia.backend.catalog.Pricing.buyerPrice(product);

            BigDecimal subtotal = unitPrice.multiply(
                    BigDecimal.valueOf(itemRequest.getQuantity())
            );

            OrderItem orderItem = OrderItem.builder()
                    .order(savedOrder)
                    .productId(product.getId())
                    .productName(product.getName())
                    .productImage(com.omnia.backend.mapper.ProductMapper.primaryImageUrl(product))
                    .variantId(size == null ? null : size.getId())
                    .variantInfo(size == null ? null
                            : com.omnia.backend.catalog.ProductSizes.orderInfo(
                                    com.omnia.backend.catalog.ListingRules.kindOf(product),
                                    size))
                    .unitPrice(unitPrice)
                    .unitPriceLek(com.omnia.backend.catalog.LekPricing.unitPriceLek(product))
                    .quantity(itemRequest.getQuantity())
                    .subtotal(subtotal)
                    .build();

            totalAmount = totalAmount.add(subtotal);
            subtotalLek = subtotalLek.add(DeliveryPricing.lineLek(
                    orderItem.getUnitPriceLek(), itemRequest.getQuantity(), subtotal, lekRate));
            orderItems.add(orderItem);
        }

        orderItemRepository.saveAll(orderItems);

        BigDecimal subtotalAmount =
                totalAmount.setScale(2, RoundingMode.HALF_UP);

        validateCouponForCheckout(
                appliedCoupon,
                user,
                subtotalAmount
        );

        BigDecimal discountAmount =
                calculateCouponDiscount(
                        appliedCoupon,
                        subtotalAmount
                );

        boolean freeShippingCoupon =
                appliedCoupon != null
                        && appliedCoupon
                        .getDiscountType()
                        == DiscountType.FREE_SHIPPING;

        BigDecimal shippingFee =
                DeliveryPricing.standardFee(
                        deliveryZone, subtotalLek, freeShippingCoupon, lekRate);

        BigDecimal finalTotal = subtotalAmount
                .add(shippingFee)
                .subtract(discountAmount)
                .max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);

        savedOrder.setSubtotalAmount(subtotalAmount);
        savedOrder.setShippingFee(shippingFee);
        savedOrder.setDiscountAmount(discountAmount);
        savedOrder.setCouponCode(couponCode);
        savedOrder.setTotalAmount(finalTotal);

        Order finalOrder = orderRepository.save(savedOrder);

        Payment payment = Payment.builder()
                .order(finalOrder)
                .method(PaymentMethod.CASH_ON_DELIVERY)
                .status(PaymentStatus.PENDING)
                .build();
        if (appliedCoupon != null) {
            OrderCoupon orderCoupon =
                    OrderCoupon.builder()
                            .order(finalOrder)
                            .coupon(appliedCoupon)
                            .discountAmount(
                                    discountAmount
                            )
                            .build();

            orderCouponRepository.save(
                    orderCoupon
            );
        }

        paymentRepository.save(payment);
        publishOrderStatusChangedEvent(
                finalOrder
        );
        if (cartReminders != null) cartReminders.clear(user.getId());

        return OrderMapper.toResponse(
                finalOrder,
                orderItems,
                payment
        );
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getMyOrders() {

        User user = getCurrentUser();

        return orderRepository.findByUserId(user.getId())
                .stream()
                .map(order -> {
                    List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
                    return mapOrderResponse(order, items);
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(Long id) {

        User user = getCurrentUser();

        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));

        if (!isBuyer(order, user)) {
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to access this order");
        }

        List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());

        return mapOrderResponse(order, items);
    }
    @Override
    @Transactional
    public OrderResponse cancelMyOrder(Long id) {

        User user = getCurrentUser();

        Order order = orderRepository.findById(id)
                .orElseThrow(
                        () -> new ResourceNotFoundException(
                                "Order not found"
                        )
                );

        if (!isBuyer(order, user)) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "You are not allowed to cancel this order"
            );
        }

        if (payPalOrderGuard != null) payPalOrderGuard.check(order, true);

        OrderStatus currentStatus =
                order.getStatus();

        if (currentStatus == OrderStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "Order is already cancelled"
            );
        }

        if (currentStatus == OrderStatus.SHIPPED
                || currentStatus == OrderStatus.DELIVERED) {
            throw new IllegalArgumentException(
                    "Shipped or delivered orders cannot be cancelled"
            );
        }

        // A cash-on-delivery order is the buyer's to cancel only until the seller confirms it. After
        // that the shop is preparing it: the seller, Omnia, or the courier (a failed delivery that
        // returns to the shop) cancel it. Online payments keep their own rule (PayPalOrderGuard).
        if (currentStatus != OrderStatus.PENDING) {
            boolean paidOnline = paymentRepository.findByOrderId(order.getId())
                    .map(payment -> payment.getMethod() != PaymentMethod.CASH_ON_DELIVERY)
                    .orElse(false);
            if (!paidOnline) {
                throw new IllegalArgumentException(
                        "Porosia është konfirmuar dhe nuk anulohet më nga këtu. Kontakto shitësin ose Omnia-n."
                );
            }
        }

        List<OrderItem> items =
                orderItemRepository.findByOrderId(
                        order.getId()
                );

        for (OrderItem item : byProductId(items)) {

            Product product =
                    productRepository.findByIdForUpdate(
                                    item.getProductId()
                            )
                            .orElseThrow(
                                    () -> new ResourceNotFoundException(
                                            "Product not found"
                                    )
                            );

            // Back to the line's size (product stock stays the sum), or to the
            // product when it has no sizes.
            com.omnia.backend.catalog.SizeStock.restore(
                    product,
                    item.getVariantId(),
                    item.getQuantity()
            );
        }

        order.setStatus(OrderStatus.CANCELLED);

        Order cancelledOrder =
                orderRepository.save(order);
        recordOrderStatusChange(
                cancelledOrder,
                currentStatus,
                OrderStatus.CANCELLED,
                user
        );
        publishOrderStatusChangedEvent(
                cancelledOrder
        );



        return mapOrderResponse(
                cancelledOrder,
                items
        );
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getOrdersForOrganization(
            Long organizationId
    ) {
        organizationAccessService
                .requireCanAccessOrganization(
                        organizationId
                );

        return orderRepository
                .findAllByOrganizationIdOrderByCreatedAtDesc(
                        organizationId
                )
                .stream()
                .map(order -> {
                    List<OrderItem> items =
                            orderItemRepository.findByOrderId(
                                    order.getId()
                            );

                    return mapOrderResponse(
                            order,
                            items
                    );
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse>
    getOrderStatusHistoryForOrganization(
            Long organizationId,
            Long orderId
    ) {
        organizationAccessService
                .requireCanAccessOrganization(
                        organizationId
                );

        requireOrderForOrganization(
                organizationId,
                orderId
        );

        return getOrderStatusHistoryForAdmin(
                orderId
        );
    }

    @Override
    @Transactional
    public OrderResponse updateOrderStatusForOrganization(
            Long organizationId,
            Long orderId,
            OrderStatus status
    ) {
        organizationAccessService
                .requireCanManageOrders(
                        organizationId
                );

        requireOrderForOrganization(
                organizationId,
                orderId
        );

        return updateOrderStatusForAdmin(
                orderId,
                status
        );
    }

    private Order requireOrderForOrganization(
            Long organizationId,
            Long orderId
    ) {
        Order order =
                orderRepository.findById(orderId)
                        .orElseThrow(
                                () -> new ResourceNotFoundException(
                                        "Order not found"
                                )
                        );

        if (order.getOrganization() == null
                || !organizationId.equals(
                order.getOrganization().getId()
        )) {
            throw new ResourceNotFoundException(
                    "Order not found"
            );
        }

        return order;
    }
    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getAllOrdersForAdmin() {

        return orderRepository
                .findAllByOrderByCreatedAtDesc()
                .stream()
                .map(order -> {
                    List<OrderItem> items =
                            orderItemRepository.findByOrderId(
                                    order.getId()
                            );

                    return mapOrderResponse(
                            order,
                            items
                    );
                })
                .toList();
    }
    @Override
    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse>
    getOrderStatusHistoryForAdmin(
            Long id
    ) {
        if (!orderRepository.existsById(id)) {
            throw new ResourceNotFoundException(
                    "Order not found"
            );
        }

        return orderStatusHistoryRepository
                .findAllForOrder(id)
                .stream()
                .map(history -> {
                    User changedByUser =
                            history.getChangedByUser();

                    return OrderStatusHistoryResponse
                            .builder()
                            .id(history.getId())
                            .orderId(id)
                            .fromStatus(
                                    history.getFromStatus()
                            )
                            .toStatus(
                                    history.getToStatus()
                            )
                            .changedByUserId(
                                    changedByUser == null
                                            ? null
                                            : changedByUser.getId()
                            )
                            .changedByName(
                                    getChangedByDisplayName(
                                            changedByUser
                                    )
                            )
                            .changedAt(
                                    history.getChangedAt()
                            )
                            .build();
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse> getMyOrderStatusHistory(Long id) {
        User user = getCurrentUser();
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        if (!isBuyer(order, user))
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to access this order");
        // Customer tracking does not expose staff names or user identifiers.
        return orderStatusHistoryRepository.findAllForOrder(id).stream()
                .map(history -> OrderStatusHistoryResponse.builder()
                        .id(history.getId()).orderId(id).fromStatus(history.getFromStatus())
                        .toStatus(history.getToStatus()).changedAt(history.getChangedAt()).build())
                .toList();
    }

    /** An order placed without an account belongs to no signed-in buyer. */
    private static boolean isBuyer(Order order, User user) {
        return order.getUser() != null && order.getUser().getId().equals(user.getId());
    }

    private String getChangedByDisplayName(
            User user
    ) {
        if (user == null) {
            return "System";
        }

        String firstName =
                user.getFirstName() == null
                        ? ""
                        : user.getFirstName().trim();

        String lastName =
                user.getLastName() == null
                        ? ""
                        : user.getLastName().trim();

        String fullName =
                (firstName + " " + lastName)
                        .trim();

        if (!fullName.isEmpty()) {
            return fullName;
        }

        if (user.getUsername() != null
                && !user.getUsername()
                .trim()
                .isEmpty()) {
            return user.getUsername().trim();
        }

        return user.getEmail();
    }


    @Override
    @Transactional
    public OrderResponse updateOrderStatusForAdmin(
            Long id,
            OrderStatus newStatus
    ) {
        if (newStatus == null) {
            throw new IllegalArgumentException(
                    "Order status is required"
            );
        }

        Order order = orderRepository.findById(id)
                .orElseThrow(
                        () -> new ResourceNotFoundException(
                                "Order not found"
                        )
                );

        if (payPalOrderGuard != null) payPalOrderGuard.check(order, newStatus == OrderStatus.CANCELLED);

        OrderStatus currentStatus =
                order.getStatus();

        List<OrderItem> items =
                orderItemRepository.findByOrderId(
                        order.getId()
                );

        if (currentStatus == newStatus) {
            return mapOrderResponse(
                    order,
                    items
            );
        }

        if (!isAllowedAdminStatusTransition(
                currentStatus,
                newStatus
        )) {
            throw new IllegalArgumentException(
                    "Invalid order status transition: "
                            + currentStatus
                            + " -> "
                            + newStatus
            );
        }

        if (newStatus == OrderStatus.CANCELLED) {
            restoreOrderStock(items);
        }

        order.setStatus(newStatus);

        Order savedOrder =
                orderRepository.save(order);
        if (newStatus == OrderStatus.DELIVERED) {
            markCashOnDeliveryAsPaid(savedOrder);
        }
        recordOrderStatusChange(
                savedOrder,
                currentStatus,
                newStatus,
                getCurrentUser()
        );
        publishOrderStatusChangedEvent(
                savedOrder
        );


        return mapOrderResponse(
                savedOrder,
                items
        );
    }
    @Override
    @Transactional
    public OrderResponse cancelUndeliveredOrder(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        if (payPalOrderGuard != null) payPalOrderGuard.check(order, true);
        OrderStatus currentStatus = order.getStatus();
        if (currentStatus != OrderStatus.SHIPPED) {
            throw new IllegalArgumentException(
                    "Only a shipped order can be returned: " + currentStatus);
        }
        List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
        restoreOrderStock(items);
        order.setStatus(OrderStatus.CANCELLED);
        Order savedOrder = orderRepository.save(order);
        recordOrderStatusChange(savedOrder, currentStatus, OrderStatus.CANCELLED, getCurrentUser());
        publishOrderStatusChangedEvent(savedOrder);
        return mapOrderResponse(savedOrder, items);
    }

    private Coupon findCouponForCheckout(
            String couponCode
    ) {
        if (couponCode == null) {
            return null;
        }

        Coupon coupon =
                couponRepository.findByCodeForUpdate(
                                couponCode
                        )
                        .orElseThrow(
                                () -> new IllegalArgumentException(
                                        "Invalid coupon code"
                                )
                        );

        if (coupon.getOrganization() != null) {
            throw new IllegalArgumentException(
                    "Organization coupon requires checkout endpoint"
            );
        }

        if (coupon.getStatus() != CouponStatus.ACTIVE) {
            throw new IllegalArgumentException(
                    "Coupon is inactive"
            );
        }

        LocalDateTime now = LocalDateTime.now();

        if (coupon.getStartDate() != null
                && now.isBefore(coupon.getStartDate())) {
            throw new IllegalArgumentException(
                    "Coupon is not active yet"
            );
        }

        if (coupon.getEndDate() != null
                && now.isAfter(coupon.getEndDate())) {
            throw new IllegalArgumentException(
                    "Coupon has expired"
            );
        }

        return coupon;
    }

    private void validateCouponForCheckout(
            Coupon coupon,
            User user,
            BigDecimal subtotalAmount
    ) {
        if (coupon == null) {
            return;
        }

        BigDecimal minimumOrderAmount =
                coupon.getMinimumOrderAmount() == null
                        ? BigDecimal.ZERO
                        : coupon.getMinimumOrderAmount();

        if (subtotalAmount.compareTo(
                minimumOrderAmount
        ) < 0) {
            throw new IllegalArgumentException(
                    "Minimum order amount for coupon is not reached"
            );
        }

        if (coupon.getUsageLimit() != null) {
            long totalUsages =
                    orderCouponRepository
                            .countUsagesExcludingStatus(
                                    coupon.getId(),
                                    OrderStatus.CANCELLED
                            );

            if (totalUsages
                    >= coupon.getUsageLimit()) {
                throw new IllegalArgumentException(
                        "Coupon usage limit has been reached"
                );
            }
        }

        if (coupon.getPerUserLimit() != null) {
            long userUsages =
                    orderCouponRepository
                            .countUserUsagesExcludingStatus(
                                    coupon.getId(),
                                    user.getId(),
                                    OrderStatus.CANCELLED
                            );

            if (userUsages
                    >= coupon.getPerUserLimit()) {
                throw new IllegalArgumentException(
                        "Coupon usage limit for this user has been reached"
                );
            }
        }
    }
    private BigDecimal calculateCouponDiscount(
            Coupon coupon,
            BigDecimal subtotalAmount
    ) {
        if (coupon == null) {
            return BigDecimal.ZERO;
        }

        BigDecimal discountAmount =
                switch (
                        coupon.getDiscountType()
                        ) {
                    case PERCENTAGE ->
                            subtotalAmount
                                    .multiply(
                                            coupon.getDiscountValue()
                                    )
                                    .divide(
                                            new BigDecimal("100"),
                                            2,
                                            RoundingMode.HALF_UP
                                    );

                    case FIXED ->
                            coupon.getDiscountValue();

                    case FREE_SHIPPING ->
                            BigDecimal.ZERO;
                };

        return discountAmount
                .max(BigDecimal.ZERO)
                .min(subtotalAmount)
                .setScale(
                        2,
                        RoundingMode.HALF_UP
                );
    }
    private void recordOrderStatusChange(
            Order order,
            OrderStatus fromStatus,
            OrderStatus toStatus,
            User changedByUser
    ) {
        OrderStatusHistory history =
                OrderStatusHistory.builder()
                        .order(order)
                        .fromStatus(fromStatus)
                        .toStatus(toStatus)
                        .changedByUser(changedByUser)
                        .build();

        orderStatusHistoryRepository.save(
                history
        );
    }
    private void publishOrderStatusChangedEvent(
            Order order
    ) {
        if (order == null) {
            return;
        }

        if (notificationWriter != null) notificationWriter.order(order);

        String recipientEmail =
                order.getShippingEmail();

        if ((recipientEmail == null
                || recipientEmail.trim().isEmpty())
                && order.getUser() != null) {
            recipientEmail =
                    order.getUser().getEmail();
        }

        if (recipientEmail == null
                || recipientEmail.trim().isEmpty()) {
            return;
        }

        String recipientName =
                order.getShippingName();

        if ((recipientName == null
                || recipientName.trim().isEmpty())
                && order.getUser() != null) {
            recipientName =
                    order.getUser().getUsername();
        }

        eventPublisher.publishEvent(
                new OrderStatusChangedEvent(
                        recipientEmail.trim(),
                        recipientName,
                        order.getId(),
                        order.getStatus(),
                        order.getTotalAmount()
                )
        );
    }


    private boolean isAllowedAdminStatusTransition(
            OrderStatus currentStatus,
            OrderStatus newStatus
    ) {
        if (currentStatus == null) {
            return newStatus == OrderStatus.PENDING;
        }

        switch (currentStatus) {
            case PENDING:
                return newStatus == OrderStatus.CONFIRMED
                        || newStatus == OrderStatus.CANCELLED;

            case CONFIRMED:
                return newStatus == OrderStatus.PROCESSING
                        || newStatus == OrderStatus.CANCELLED;

            case PROCESSING:
                return newStatus == OrderStatus.SHIPPED
                        || newStatus == OrderStatus.CANCELLED;

            case SHIPPED:
                return newStatus == OrderStatus.DELIVERED;

            case DELIVERED:
            case CANCELLED:
            default:
                return false;
        }
    }
    private OrderResponse mapOrderResponse(
            Order order,
            List<OrderItem> items
    ) {
        Payment payment =
                paymentRepository.findByOrderId(
                                order.getId()
                        )
                        .orElse(null);

        OrderResponse response = OrderMapper.toResponse(order, items, payment);
        java.util.Map<Long, String> photoUrls = new java.util.HashMap<>();
        if (response.getItems() != null) {
            for (com.omnia.backend.dto.response.OrderItemResponse item : response.getItems()) {
                if (item.getProductId() == null ||
                        (item.getProductImage() != null && !item.getProductImage().isBlank())) continue;
                Long productId = item.getProductId();
                if (!photoUrls.containsKey(productId)) {
                    photoUrls.put(productId, productRepository.findById(productId)
                            .map(com.omnia.backend.mapper.ProductMapper::primaryImageUrl)
                            .orElse(null));
                }
                item.setProductImage(photoUrls.get(productId));
            }
        }
        return response;
    }

    private void markCashOnDeliveryAsPaid(
            Order order
    ) {
        Payment payment =
                paymentRepository.findByOrderId(
                                order.getId()
                        )
                        .orElseThrow(
                                () -> new ResourceNotFoundException(
                                        "Payment not found for order"
                                )
                        );

        if (payment.getMethod()
                != PaymentMethod.CASH_ON_DELIVERY) {
            return;
        }

        if (payment.getStatus()
                == PaymentStatus.SUCCESS) {
            return;
        }

        if (payment.getStatus()
                != PaymentStatus.PENDING) {
            throw new IllegalStateException(
                    "Cash on delivery payment is not pending"
            );
        }

        payment.setStatus(PaymentStatus.SUCCESS);
        payment.setPaidAt(
                java.time.LocalDateTime.now()
        );
        paymentRepository.save(payment);

    }

    /**
     * Products are locked in ascending ID order, as checkout and PayPal group cancellation do, so
     * two transactions touching the same products can never wait on each other in a cycle.
     */
    static List<OrderItem> byProductId(
            List<OrderItem> items
    ) {
        List<OrderItem> sorted = new ArrayList<>(items);
        sorted.sort(java.util.Comparator.comparing(
                OrderItem::getProductId,
                java.util.Comparator.nullsLast(Long::compareTo)
        ));
        return sorted;
    }

    private void restoreOrderStock(
            List<OrderItem> items
    ) {
        for (OrderItem item : byProductId(items)) {

            Product product =
                    productRepository.findByIdForUpdate(
                                    item.getProductId()
                            )
                            .orElseThrow(
                                    () -> new ResourceNotFoundException(
                                            "Product not found"
                                    )
                            );

            // Back to the line's size (product stock stays the sum), or to the
            // product when it has no sizes.
            com.omnia.backend.catalog.SizeStock.restore(
                    product,
                    item.getVariantId(),
                    item.getQuantity()
            );
        }
    }

    private User getCurrentUser() {

        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        // An integration token acts for its shop and is nobody's account: a status change it
        // makes is recorded without a user, never under a username that happens to match.
        if (authentication instanceof
                com.omnia.backend.security.integration.IntegrationAuthentication) {
            return null;
        }

        String usernameOrEmail = authentication.getName();

        return userRepository.findByEmail(usernameOrEmail)
                .or(() -> userRepository.findByUsername(usernameOrEmail))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
