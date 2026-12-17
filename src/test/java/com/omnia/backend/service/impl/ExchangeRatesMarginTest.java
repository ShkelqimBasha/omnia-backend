package com.omnia.backend.service.impl;

import com.omnia.backend.catalog.LekPricing;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The platform's margin on the rate that turns a Lek price into its euro price. */
class ExchangeRatesMarginTest {

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    void marginLowersTheRateSoTheEuroPriceComesOutHigher() {
        assertEquals(n("86"), ExchangeRates.pricingRate(n("87"), n("1")));
        assertEquals(n("88.3182"), ExchangeRates.pricingRate(n("89.3182"), n("1")));
        // 7500 Lek: 83.97 -> 84 € at the plain rate, 84.92 -> 85 € with the margin.
        assertEquals(n("84.00"), LekPricing.euroPrice(n("7500"), n("89.3182")));
        assertEquals(n("85.00"), LekPricing.euroPrice(n("7500"), ExchangeRates.pricingRate(n("89.3182"), n("1"))));
    }

    @Test
    void noMarginOrAnAbsurdOneLeavesThePlainRate() {
        assertEquals(n("89.3182"), ExchangeRates.pricingRate(n("89.3182"), BigDecimal.ZERO));
        assertEquals(n("89.3182"), ExchangeRates.pricingRate(n("89.3182"), n("45")));
        assertEquals(n("89.3182"), ExchangeRates.pricingRate(n("89.3182"), n("500")));
        assertEquals(LekPricing.SEED_RATE, ExchangeRates.pricingRate((ExchangeRates) null));
    }
}
