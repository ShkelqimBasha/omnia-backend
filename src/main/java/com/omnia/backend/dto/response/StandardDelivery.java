package com.omnia.backend.dto.response;

import java.math.BigDecimal;

/**
 * The standard delivery rule for clients: one fee per seller, by the buyer's city, free when that
 * seller's subtotal in Lek is strictly above {@code freeAboveLek}.
 *
 * @param lekRate      Lek per 1 EUR now, the rate the euro fees below and the subtotals are counted at
 * @param tiranaFee    {@code tiranaFeeLek} in euro, as an order placed now would store it
 * @param otherCityFee {@code otherCityFeeLek} in euro, as an order placed now would store it
 */
public record StandardDelivery(BigDecimal tiranaFeeLek, BigDecimal otherCityFeeLek, BigDecimal freeAboveLek,
                               BigDecimal lekRate, BigDecimal tiranaFee, BigDecimal otherCityFee) {
}
