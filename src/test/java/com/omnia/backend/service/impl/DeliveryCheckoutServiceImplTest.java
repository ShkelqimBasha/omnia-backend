package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.CreateOrderItemRequest;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.response.CheckoutResponse;
import com.omnia.backend.entity.*;
import com.omnia.backend.enums.CouponStatus;
import com.omnia.backend.enums.DiscountType;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.event.OrderStatusChangedEvent;
import com.omnia.backend.repository.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeliveryCheckoutServiceImplTest {

    @Mock
    private CheckoutGroupRepository checkoutGroupRepository;

    @Mock
    private CheckoutGroupCouponRepository
            checkoutGroupCouponRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private OrderCouponRepository orderCouponRepository;

    @Mock
    private OrderItemRepository orderItemRepository;

    @Mock
    private OrderStatusHistoryRepository
            orderStatusHistoryRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private CouponRepository couponRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private CheckoutServiceImpl checkoutService;

    private User currentUser;

    @BeforeEach
    void setUp() {
        checkoutService = new CheckoutServiceImpl(
                checkoutGroupRepository,
                checkoutGroupCouponRepository,
                orderRepository,
                orderCouponRepository,
                orderItemRepository,
                orderStatusHistoryRepository,
                productRepository,
                userRepository,
                couponRepository,
                paymentRepository,
                eventPublisher
        );

        currentUser = User.builder()
                .id(1L)
                .username("shkelqim")
                .email("shkelqim@example.com")
                .build();

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        "shkelqim@example.com",
                        null,
                        AuthorityUtils.NO_AUTHORITIES
                );

        SecurityContextHolder
                .getContext()
                .setAuthentication(authentication);

        when(
                userRepository.findByEmail(
                        "shkelqim@example.com"
                )
        ).thenReturn(Optional.of(currentUser));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private CreateOrderRequest deliveryRequest(int companyCount) {
        for (int index = 1; index <= companyCount; index++) {
            long id = index;
            Organization company = Organization.builder().id(id).name("Company " + id)
                    .status(OrganizationStatus.ACTIVE).build();
            Product product = Product.builder().id(id).name("Product " + id).organization(company)
                    .price(new BigDecimal("100.00")).stock(10).build();
            when(productRepository.findByIdForUpdate(id)).thenReturn(Optional.of(product));
        }
        when(checkoutGroupRepository.save(any())).thenAnswer(call -> {
            CheckoutGroup group = call.getArgument(0); group.setId(100L); return group;
        });
        AtomicLong ids = new AtomicLong(1L);
        when(orderRepository.save(any())).thenAnswer(call -> {
            Order order = call.getArgument(0); order.setId(ids.getAndIncrement()); return order;
        });
        return CreateOrderRequest.builder().shippingName("Buyer").shippingEmail("buyer@example.com")
                .shippingPhone("123").shippingAddress("Street, Building 1, Tirana")
                .items(java.util.stream.IntStream.rangeClosed(1, companyCount)
                        .mapToObj(index -> CreateOrderItemRequest.builder().productId((long) index).quantity(1).build()).toList())
                .deliveryMethod(com.omnia.backend.enums.DeliveryMethod.EXPRESS_24H)
                .expectedExpressSurcharge(new BigDecimal("5.00"))
                .shippingLatitude(new BigDecimal("41.3275000"))
                .shippingLongitude(new BigDecimal("19.8187000")).build();
    }

    @Test void expressSurchargeIsChargedOnceAcrossThreeCompaniesAndCoordinatesAreSaved() {
        CheckoutResponse result = checkoutService.checkout(deliveryRequest(3));
        assertEquals(new BigDecimal("5.00"), result.getShippingFee());
        assertEquals(new BigDecimal("305.00"), result.getTotalAmount());
        assertEquals(new BigDecimal("5.00"), result.getOrders().stream()
                .map(com.omnia.backend.dto.response.OrderResponse::getExpressSurcharge)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(new BigDecimal("305.00"), result.getOrders().stream()
                .map(com.omnia.backend.dto.response.OrderResponse::getTotalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        for (var order : result.getOrders()) {
            assertEquals(com.omnia.backend.enums.DeliveryMethod.EXPRESS_24H, order.getDeliveryMethod());
            assertEquals(new BigDecimal("41.3275000"), order.getShippingLatitude());
            assertEquals(new BigDecimal("19.8187000"), order.getShippingLongitude());
        }
    }

    @Test void standardDeliveryDoesNotChargeExpressSurcharge() {
        CreateOrderRequest request = deliveryRequest(2);
        request.setDeliveryMethod(com.omnia.backend.enums.DeliveryMethod.STANDARD);
        CheckoutResponse result = checkoutService.checkout(request);
        assertEquals(new BigDecimal("0.00"), result.getShippingFee());
        assertEquals(new BigDecimal("200.00"), result.getTotalAmount());
    }

    @Test void staleExpressQuoteFailsBeforeStockIsChanged() {
        CreateOrderRequest request = CreateOrderRequest.builder()
                .deliveryMethod(com.omnia.backend.enums.DeliveryMethod.EXPRESS_24H)
                .expectedExpressSurcharge(new BigDecimal("4.00")).build();
        assertThrows(IllegalArgumentException.class, () -> checkoutService.checkout(request));
        verifyNoInteractions(productRepository, orderRepository, checkoutGroupRepository);
    }

    @Test void partialOrInvalidCoordinatesFailBeforeStockIsChanged() {
        CreateOrderRequest request = CreateOrderRequest.builder().shippingLatitude(new BigDecimal("41")).build();
        assertThrows(IllegalArgumentException.class, () -> checkoutService.checkout(request));
        request.setShippingLongitude(new BigDecimal("181"));
        assertThrows(IllegalArgumentException.class, () -> checkoutService.checkout(request));
        verifyNoInteractions(productRepository, orderRepository, checkoutGroupRepository);
    }

    /** One product per company at these prices: "67.00" in euro, "6000 L" in Lek. */
    private CreateOrderRequest standard(String address, String city, String... prices) {
        CreateOrderRequest request = deliveryRequest(prices.length);
        for (int index = 0; index < prices.length; index++) {
            Product product = productRepository.findByIdForUpdate(index + 1L).orElseThrow();
            if (prices[index].endsWith(" L")) {
                product.setPrice(new BigDecimal("67.00"));
                product.setPriceCurrency("ALL");
                product.setPriceLek(new BigDecimal(prices[index].replace(" L", "")));
            } else product.setPrice(new BigDecimal(prices[index]));
        }
        request.setDeliveryMethod(com.omnia.backend.enums.DeliveryMethod.STANDARD);
        request.setShippingAddress(address);
        request.setShippingCity(city);
        return request;
    }

    private List<String> fees(CreateOrderRequest request) {
        return checkoutService.checkout(request).getOrders().stream().map(o -> o.getShippingFee().toPlainString()).toList();
    }

    // No rates service here: the seeded 89.91 Lek per euro, so 200 L = 2.22 and 500 L = 5.56.

    @Test void theFeeFollowsTheCity() {
        CreateOrderRequest request = standard("Rruga e Tiranës 5", "Tiranë", "20.00");
        assertEquals(List.of("2.22"), fees(request));
        request.setShippingCity("Durrës");
        assertEquals(List.of("5.56"), fees(request));
    }

    @Test void withoutACityTheAddressDecidesAndAnUnclearOneIsAnotherCity() {
        CreateOrderRequest request = standard("Rruga X 5, Tirana", null, "20.00");
        assertEquals(List.of("2.22"), fees(request));
        request.setShippingAddress("Rruga X 5");
        assertEquals(List.of("5.56"), fees(request));
    }

    @Test void eachSellerPaysItsOwnFeeAndIsFreeOnlyAboveSixThousandLek() {
        CheckoutResponse result = checkoutService.checkout(
                standard("Rruga X 5", "Vlorë", "6000 L", "6001 L", "66.78", "66.79"));
        assertEquals(List.of("5.56", "0.00", "5.56", "0.00"),
                result.getOrders().stream().map(o -> o.getShippingFee().toPlainString()).toList());
        assertEquals(new BigDecimal("11.12"), result.getShippingFee());
        assertEquals("Rruga X 5, Vlorë", result.getOrders().get(0).getShippingAddress());
        assertEquals(0, new BigDecimal("89.91").compareTo(result.getOrders().get(0).getLekRate()));
    }

    @Test void lekAndEuroLinesOfOneSellerAreAddedInLek() {
        CreateOrderRequest request = standard("Rruga X 5", "Tiranë", "5000 L", "11.12");
        Product first = productRepository.findByIdForUpdate(1L).orElseThrow();
        Product second = productRepository.findByIdForUpdate(2L).orElseThrow();
        second.setOrganization(first.getOrganization());
        assertEquals(List.of("2.22"), fees(request)); // 5 000 + 1 000 = 6 000
        second.setPrice(new BigDecimal("11.23"));
        assertEquals(List.of("0.00"), fees(request)); // 5 000 + 1 010
    }

    @Test void aFreeShippingCouponIsStillFreeOutsideTirana() {
        CreateOrderRequest request = standard("Rruga X 5", "Durrës", "20.00", "20.00");
        request.setCouponCode("FALAS");
        when(couponRepository.findByCodeForUpdate("FALAS")).thenReturn(Optional.of(Coupon.builder().id(1L).code("FALAS")
                .organization(Organization.builder().id(1L).build()).status(CouponStatus.ACTIVE)
                .discountType(DiscountType.FREE_SHIPPING).discountValue(BigDecimal.ZERO).build()));
        assertEquals(List.of("0.00", "5.56"), fees(request));
    }

    @Test void expressIsAddedToTheCityFee() {
        CreateOrderRequest request = standard("Rruga X 5", "Durrës", "20.00");
        request.setDeliveryMethod(com.omnia.backend.enums.DeliveryMethod.EXPRESS_24H);
        assertEquals(List.of("10.56"), fees(request));
    }

    @Test void aZoneThatContradictsTheCityFailsBeforeStockIsChanged() {
        CreateOrderRequest request = CreateOrderRequest.builder().shippingAddress("Rruga X 5").shippingCity("Durrës")
                .deliveryZone(com.omnia.backend.enums.DeliveryZone.TIRANA).build();
        assertThrows(IllegalArgumentException.class, () -> checkoutService.checkout(request));
        verifyNoInteractions(productRepository, orderRepository, checkoutGroupRepository);
    }
}
