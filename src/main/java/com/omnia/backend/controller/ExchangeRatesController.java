package com.omnia.backend.controller;

import com.omnia.backend.service.impl.ExchangeRates;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * The stored exchange rates, units per 1 EUR: the web shows prices in Lek, dollars and pounds
 * with them. Public, no personal data.
 */
@RestController
public class ExchangeRatesController {

    private final ExchangeRates rates;

    public ExchangeRatesController(ExchangeRates rates) {
        this.rates = rates;
    }

    @GetMapping("/api/rates")
    public ResponseEntity<ExchangeRates.Rates> rates() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(rates.current());
    }
}
