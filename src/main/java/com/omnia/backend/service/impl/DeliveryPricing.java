package com.omnia.backend.service.impl;

import com.omnia.backend.dto.response.StandardDelivery;
import com.omnia.backend.enums.DeliveryZone;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Delivery prices. The standard fee is per seller and set in Lek, by the buyer's city; orders keep it in
 * euro at their own rate. The express surcharge is one per checkout, in euro.
 */
public final class DeliveryPricing {
    public static final BigDecimal DEFAULT_EXPRESS_SURCHARGE = new BigDecimal("5.00");
    /** Standard delivery is free when one seller's subtotal in Lek is above this amount (strictly greater). */
    public static final BigDecimal FREE_ABOVE_LEK = new BigDecimal("6000");
    /** Standard delivery fee per seller in Tirana, up to {@link #FREE_ABOVE_LEK}. */
    public static final BigDecimal TIRANA_FEE_LEK = new BigDecimal("200");
    /** Standard delivery fee per seller in every other city, up to {@link #FREE_ABOVE_LEK}. */
    public static final BigDecimal OTHER_CITY_FEE_LEK = new BigDecimal("500");
    private DeliveryPricing() {}

    /**
     * An order line in whole Lek, as the buyer sees it: the fixed Lek price times the quantity for a
     * Lek-priced product ({@code unitPriceLek} not null), else its euro total at {@code lekRate} rounded to 10 Lek.
     */
    public static BigDecimal lineLek(BigDecimal unitPriceLek, int quantity, BigDecimal euroSubtotal, BigDecimal lekRate) {
        return unitPriceLek != null ? unitPriceLek.multiply(BigDecimal.valueOf(quantity)).setScale(0, RoundingMode.HALF_UP)
                : euroSubtotal.multiply(lekRate).setScale(-1, RoundingMode.HALF_UP);
    }

    /** One seller's standard delivery fee in euro; {@code subtotalLek} is the sum of its {@link #lineLek lines}. */
    public static BigDecimal standardFee(DeliveryZone zone, BigDecimal subtotalLek, boolean freeShippingCoupon,
                                         BigDecimal lekRate) {
        if (freeShippingCoupon || subtotalLek.signum() == 0 || subtotalLek.compareTo(FREE_ABOVE_LEK) > 0)
            return BigDecimal.ZERO.setScale(2);
        return feeEuro(zone, lekRate);
    }

    /** The zone's fee in euro cents: back in Lek at the same rate it is less than 1 Lek off, so it shows as the exact fee. */
    static BigDecimal feeEuro(DeliveryZone zone, BigDecimal lekRate) {
        return (zone == DeliveryZone.TIRANA ? TIRANA_FEE_LEK : OTHER_CITY_FEE_LEK).divide(lekRate, 2, RoundingMode.HALF_UP);
    }

    /** The lowest Lek price that alone gets free delivery: in whole Lek it is above {@link #FREE_ABOVE_LEK}. */
    public static final BigDecimal FREE_FROM_LEK = FREE_ABOVE_LEK.add(new BigDecimal("0.5"));

    /** The lowest euro price that alone gets free delivery: its Lek, rounded to 10, is above {@link #FREE_ABOVE_LEK}. */
    public static BigDecimal freeFromEuro(BigDecimal lekRate) {
        return FREE_ABOVE_LEK.add(BigDecimal.valueOf(5)).divide(lekRate, 2, RoundingMode.CEILING);
    }

    /** The rule as clients read it. */
    public static StandardDelivery standard(BigDecimal lekRate) {
        return new StandardDelivery(TIRANA_FEE_LEK, OTHER_CITY_FEE_LEK, FREE_ABOVE_LEK, lekRate,
                feeEuro(DeliveryZone.TIRANA, lekRate), feeEuro(DeliveryZone.OTHER, lekRate));
    }

    public static BigDecimal validateSurcharge(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
                || amount.compareTo(new BigDecimal("10000.00")) > 0)
            throw new IllegalArgumentException("Invalid express delivery configuration");
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }
    public static List<BigDecimal> allocate(BigDecimal surcharge, int orderCount) {
        if (orderCount <= 0) throw new IllegalArgumentException("No orders to allocate delivery fee");
        long cents = validateSurcharge(surcharge).movePointRight(2).longValueExact();
        List<BigDecimal> amounts = new ArrayList<>();
        for (int index = 0; index < orderCount; index++)
            amounts.add(BigDecimal.valueOf(cents / orderCount + (index < cents % orderCount ? 1 : 0), 2));
        return amounts;
    }
}
