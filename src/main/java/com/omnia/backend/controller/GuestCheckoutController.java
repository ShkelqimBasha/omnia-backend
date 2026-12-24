package com.omnia.backend.controller;

import com.omnia.backend.dto.request.GuestCheckoutRequest;
import com.omnia.backend.dto.response.CheckoutResponse;
import com.omnia.backend.dto.response.StandardDelivery;
import com.omnia.backend.security.throttle.ClientIp;
import com.omnia.backend.service.impl.DeliveryPricing;
import com.omnia.backend.service.impl.ExchangeRates;
import com.omnia.backend.service.impl.GuestCheckoutService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/** Public: ordering without an account, cash on delivery. */
@RestController
@RequestMapping("/api/guest-orders")
public class GuestCheckoutController {

    private final GuestCheckoutService service;
    private final ExchangeRates exchangeRates;
    private final BigDecimal expressSurcharge;

    public GuestCheckoutController(GuestCheckoutService service, ExchangeRates exchangeRates,
                                   @Value("${omnia.delivery.express-surcharge:5.00}") BigDecimal expressSurcharge) {
        this.service = service;
        this.exchangeRates = exchangeRates;
        this.expressSurcharge = expressSurcharge;
    }

    public record Options(boolean enabled, BigDecimal expressSurcharge, StandardDelivery standard) {
    }

    @GetMapping("/options")
    public Options options() {
        return new Options(service.enabled(), DeliveryPricing.validateSurcharge(expressSurcharge),
                DeliveryPricing.standard(exchangeRates.lekRate()));
    }

    @PostMapping
    public ResponseEntity<CheckoutResponse> place(@Valid @RequestBody GuestCheckoutRequest request,
                                                  HttpServletRequest http) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.place(request, ClientIp.of(http)));
    }

    @GetMapping("/{reference}")
    public ResponseEntity<CheckoutResponse> find(@PathVariable String reference) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.find(reference));
    }
}
