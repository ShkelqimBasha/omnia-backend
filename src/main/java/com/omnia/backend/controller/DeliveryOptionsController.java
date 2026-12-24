package com.omnia.backend.controller;

import com.omnia.backend.dto.response.StandardDelivery;
import com.omnia.backend.service.impl.DeliveryPricing;
import com.omnia.backend.service.impl.ExchangeRates;
import java.math.BigDecimal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders/checkout/delivery-options")
public class DeliveryOptionsController {
    @Value("${omnia.delivery.express-surcharge:5.00}")
    private BigDecimal expressSurcharge = DeliveryPricing.DEFAULT_EXPRESS_SURCHARGE;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExchangeRates exchangeRates;
    @GetMapping
    public Options getOptions() {
        return new Options(DeliveryPricing.validateSurcharge(expressSurcharge),
                DeliveryPricing.standard(ExchangeRates.lekRate(exchangeRates)));
    }
    public record Options(BigDecimal expressSurcharge, StandardDelivery standard) {}
}
