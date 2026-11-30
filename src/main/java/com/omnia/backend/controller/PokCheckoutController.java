package com.omnia.backend.controller;

import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.service.impl.PokCheckoutService;
import com.omnia.backend.service.impl.PokGateway;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * Card, Apple Pay and Google Pay checkouts through POK. The keys stay on this server; the web page
 * only gets the POK order ID for POK's checkout form.
 */
@RestController
@RequestMapping(value = "/api/pok", produces = MediaType.APPLICATION_JSON_VALUE)
public class PokCheckoutController {
    private final PokCheckoutService service;
    private final PokGateway gateway;

    public PokCheckoutController(PokCheckoutService service, PokGateway gateway) {
        this.service = service;
        this.gateway = gateway;
    }

    /** {@code enabled} false: the checkout hides card payment. {@code environment} tells the form which POK to use. */
    @GetMapping("/config")
    public Map<String, Object> config() {
        String environment = gateway.environment();
        Map<String, Object> out = new HashMap<>();
        out.put("enabled", environment != null);
        out.put("environment", environment == null ? PokGateway.STAGING : environment);
        out.put("currency", "EUR");
        return out;
    }

    @PostMapping("/checkouts/{key}")
    public PokCheckoutService.View create(@PathVariable String key, @Valid @RequestBody CreateOrderRequest request) {
        return service.create(key, request);
    }

    @GetMapping("/pending")
    public PokCheckoutService.View pending() {
        return service.latest();
    }

    @GetMapping("/checkouts/{id}")
    public PokCheckoutService.View get(@PathVariable String id) {
        return service.get(id);
    }

    @GetMapping("/orders/{id}")
    public PokCheckoutService.View order(@PathVariable long id) {
        return service.forOrder(id);
    }

    @PostMapping("/checkouts/{id}/sync")
    public PokCheckoutService.View sync(@PathVariable String id) {
        return service.sync(id);
    }

    @PostMapping("/checkouts/{id}/abandon")
    public PokCheckoutService.View abandon(@PathVariable String id) {
        return service.abandon(id);
    }

    /** Signed order events. The raw body is needed for the signature, so it is read as a string. */
    @PostMapping(value = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Boolean>> webhook(
            @RequestBody String body,
            @RequestHeader(name = "X-RPay-Signature", required = false) String signature,
            @RequestHeader(name = "X-RPay-Event-Id", required = false) String eventId) {
        service.webhook(body, signature, eventId);
        return ResponseEntity.ok(Map.of("received", true));
    }
}
