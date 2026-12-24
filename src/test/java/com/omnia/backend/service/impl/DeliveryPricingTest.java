package com.omnia.backend.service.impl;
import com.omnia.backend.enums.DeliveryZone;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class DeliveryPricingTest {
 @Test void centsAreDistributedExactlyOnce() {
  assertEquals(List.of(new BigDecimal("1.67"),new BigDecimal("1.67"),new BigDecimal("1.66")),DeliveryPricing.allocate(new BigDecimal("5.00"),3));
 }
 @Test void manyCompaniesDoNotMultiplyTheFee() {
  for(int companies=1;companies<=501;companies++) {
   assertEquals(new BigDecimal("5.00"),DeliveryPricing.allocate(new BigDecimal("5.00"),companies).stream().reduce(BigDecimal.ZERO,BigDecimal::add));
  }
 }
 @Test void invalidConfigurationsAreRejected() {
  for(BigDecimal value:List.of(new BigDecimal("0"),new BigDecimal("-1"),new BigDecimal("5.001")))
   assertThrows(IllegalArgumentException.class,()->DeliveryPricing.validateSurcharge(value));
  assertThrows(IllegalArgumentException.class,()->DeliveryPricing.allocate(new BigDecimal("5"),0));
 }
 private static final BigDecimal RATE=new BigDecimal("89.91");
 private static BigDecimal fee(DeliveryZone zone,String lek) {return DeliveryPricing.standardFee(zone,new BigDecimal(lek),false,RATE);}
 @Test void theFeeDependsOnTheZoneAndIsFreeOnlyAboveSixThousandLek() {
  assertEquals(new BigDecimal("2.22"),fee(DeliveryZone.TIRANA,"1000"));
  assertEquals(new BigDecimal("5.56"),fee(DeliveryZone.OTHER,"1000"));
  assertEquals(new BigDecimal("2.22"),fee(DeliveryZone.TIRANA,"6000.00"));
  assertEquals(new BigDecimal("5.56"),fee(DeliveryZone.OTHER,"6000"));
  for(DeliveryZone zone:DeliveryZone.values()) {
   assertEquals(new BigDecimal("0.00"),fee(zone,"6001"));
   assertEquals(new BigDecimal("0.00"),fee(zone,"0"));
   assertEquals(new BigDecimal("0.00"),DeliveryPricing.standardFee(zone,new BigDecimal("1000"),true,RATE));
  }
 }
 /** Every rate ExchangeRates accepts (the seed +-25%): the stored cents show as exactly 200 and 500 Lek. */
 @Test void theStoredEuroFeeShowsAsTheExactLekFeeAtAnyAcceptedRate() {
  for(BigDecimal rate=new BigDecimal("67.44");rate.compareTo(new BigDecimal("112.38"))<=0;rate=rate.add(new BigDecimal("0.01"))) {
   assertEquals(0,new BigDecimal("200").compareTo(DeliveryPricing.lineLek(null,1,DeliveryPricing.feeEuro(DeliveryZone.TIRANA,rate),rate)),rate.toString());
   assertEquals(0,new BigDecimal("500").compareTo(DeliveryPricing.lineLek(null,1,DeliveryPricing.feeEuro(DeliveryZone.OTHER,rate),rate)),rate.toString());
  }
 }
 @Test void aLekPriceIsCountedAsTypedAndAEuroPriceAsShown() {
  assertEquals(0,new BigDecimal("6000").compareTo(DeliveryPricing.lineLek(new BigDecimal("3000.00"),2,new BigDecimal("68.00"),RATE)));
  assertEquals(0,new BigDecimal("6000").compareTo(DeliveryPricing.lineLek(null,1,new BigDecimal("66.78"),RATE)));
  assertEquals(0,new BigDecimal("6000").compareTo(DeliveryPricing.lineLek(new BigDecimal("6000.40"),1,new BigDecimal("67.00"),RATE)));
  assertEquals(0,new BigDecimal("6010").compareTo(DeliveryPricing.lineLek(null,1,new BigDecimal("66.79"),RATE)));
  assertEquals(new BigDecimal("66.79"),DeliveryPricing.freeFromEuro(RATE));
 }
}
