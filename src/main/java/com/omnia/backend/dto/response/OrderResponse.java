package com.omnia.backend.dto.response;

import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.enums.PaymentMethod;
import com.omnia.backend.enums.PaymentStatus;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderResponse {

    private Long id;

    private Long userId;

    private String checkoutReference;

    private Integer checkoutSequence;

    private Integer checkoutOrderCount;

    private Long organizationId;

    private String organizationName;

    private String organizationLogoUrl;

    private Long addressId;

    private String shippingName;

    private String shippingEmail;

    private String shippingPhone;

    private String shippingAddress;
    private String orderNotes;
    private com.omnia.backend.enums.DeliveryMethod deliveryMethod;
    private BigDecimal shippingLatitude;
    private BigDecimal shippingLongitude;
    private BigDecimal expressSurcharge;


    private BigDecimal totalAmount;

    /** Lek per 1 EUR when the order was created; null on older orders. */
    private BigDecimal lekRate;

    private BigDecimal subtotalAmount;

    private BigDecimal shippingFee;

    private BigDecimal discountAmount;

    private String couponCode;

    private OrderStatus status;

    private PaymentMethod paymentMethod;

    private PaymentStatus paymentStatus;

    private LocalDateTime paidAt;

    private String transactionId;

    private LocalDateTime createdAt;

    private List<OrderItemResponse> items;
}