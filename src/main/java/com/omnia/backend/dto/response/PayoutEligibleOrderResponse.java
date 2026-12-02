package com.omnia.backend.dto.response;

import com.omnia.backend.enums.PaymentMethod;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One order Omnia owes the seller (delivered, not paid out; PayPal paid, or cash collected by an Omnia
 * courier). totalAmount is the owed amount: for cash orders the total without the delivery fee.
 */
public record PayoutEligibleOrderResponse(
        Long orderId,
        String checkoutReference,
        LocalDateTime createdAt,
        LocalDateTime paidAt,
        LocalDateTime deliveredAt,
        BigDecimal totalAmount,
        PaymentMethod paymentMethod
) {
}
