package com.omnia.backend.dto.request;

import com.omnia.backend.enums.DeliveryMethod;
import com.omnia.backend.enums.DeliveryZone;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/** A cash-on-delivery order without an account. No coupon and no payment method: those need an account. */
public record GuestCheckoutRequest(
        /** One per attempt; sending it again returns the checkout it already created. */
        @NotNull
        @Pattern(regexp = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        String requestKey,
        @NotBlank @Size(min = 2, max = 150) String name,
        @NotBlank @Size(max = 30) String phone,
        @NotBlank @Size(min = 2, max = 80) String city,
        @NotBlank @Size(min = 3, max = 400) String address,
        @Email @Size(max = 150) String email,
        @Size(max = 500) String orderNotes,
        DeliveryMethod deliveryMethod,
        /** The zone whose fee the buyer was shown. Optional; refused when it is not the zone of the city. */
        DeliveryZone deliveryZone,
        @DecimalMin("0") @Digits(integer = 5, fraction = 2) BigDecimal expectedExpressSurcharge,
        /** Optional point on the map for the courier; both or neither (checked like an account's order). */
        @DecimalMin("-90") @DecimalMax("90") BigDecimal shippingLatitude,
        @DecimalMin("-180") @DecimalMax("180") BigDecimal shippingLongitude,
        @Valid @NotEmpty @Size(max = 100) List<@NotNull @Valid CreateOrderItemRequest> items
) {
}
