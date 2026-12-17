package com.omnia.backend.catalog;

import com.omnia.backend.entity.Product;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A price set in Lek ({@code products.price_currency = 'ALL'}): the Lek amount is what the seller
 * typed and never moves; the euro {@code price} / {@code discount_price}, which everything else
 * keeps using (cart, orders, payments, filters), follow the daily rate, rounded to a whole euro.
 */
public final class LekPricing {

    public static final String EUR = "EUR";
    public static final String ALL = "ALL";

    /** Lek per 1 EUR used when no stored rate can be read (the seed of exchange_rates). */
    public static final BigDecimal SEED_RATE = new BigDecimal("89.9100");

    /** Highest Lek price accepted, so its euro value always fits products.price. */
    public static final BigDecimal MAX_LEK = new BigDecimal("999999999.99");

    private static final BigDecimal MIN_EURO = new BigDecimal("1.00");
    private static final BigDecimal ONE_CENT = new BigDecimal("0.01");

    private LekPricing() {
    }

    public static boolean is(Product product) {
        return product != null && ALL.equals(product.getPriceCurrency()) && product.getPriceLek() != null;
    }

    /** "ALL" for a Lek-priced product, else "EUR". */
    public static String currencyOf(Product product) {
        return is(product) ? ALL : EUR;
    }

    /** The fixed Lek price of a Lek-priced product; null for a euro-priced one. */
    public static BigDecimal priceLekOf(Product product) {
        return is(product) ? product.getPriceLek() : null;
    }

    /** The fixed Lek discount price, when it is a real one (below the Lek price); else null. */
    public static BigDecimal discountPriceLekOf(Product product) {
        return is(product) ? Pricing.validDiscount(product.getPriceLek(), product.getDiscountPriceLek()) : null;
    }

    /** Rounded to a whole euro, half up (67.8 -> 68.00, 67.4 -> 67.00), and at least 1.00. */
    public static BigDecimal wholeEuro(BigDecimal euro) {
        return euro.setScale(0, RoundingMode.HALF_UP).setScale(2).max(MIN_EURO);
    }

    /** The euro price stored for a Lek price at {@code rate} Lek per 1 EUR. */
    public static BigDecimal euroPrice(BigDecimal priceLek, BigDecimal rate) {
        return wholeEuro(exact(priceLek, rate));
    }

    /**
     * The euro discount price stored for a Lek discount price, always below {@code price}: the
     * whole euro; when that is not below the price, the amount to 2 decimals; when that is still
     * not below, one cent under the price. Null without a Lek discount.
     */
    public static BigDecimal euroDiscount(BigDecimal discountPriceLek, BigDecimal rate, BigDecimal price) {
        if (discountPriceLek == null) return null;
        BigDecimal exact = exact(discountPriceLek, rate);
        BigDecimal discount = wholeEuro(exact);
        if (discount.compareTo(price) >= 0) discount = exact.setScale(2, RoundingMode.HALF_UP);
        if (discount.compareTo(price) >= 0) discount = price.subtract(ONE_CENT);
        return discount;
    }

    private static BigDecimal exact(BigDecimal lek, BigDecimal rate) {
        return lek.divide(rate, 10, RoundingMode.HALF_UP);
    }

    /**
     * The Lek unit price a buyer sees for a Lek-priced product: the Lek discount price when a
     * discount applies, else the Lek price. Null for a euro-priced product.
     */
    public static BigDecimal unitPriceLek(Product product) {
        if (!is(product) || product.isPriceOnRequest()) return null;
        boolean discounted = product.getDiscountPriceLek() != null
                && Pricing.validDiscount(product.getPrice(), product.getDiscountPrice()) != null;
        return discounted ? product.getDiscountPriceLek() : product.getPriceLek();
    }
}
