package com.omnia.backend.controller;

import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.service.impl.IntegrationOrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Integration API, version 1: the orders of the token's shop. The answers carry buyers' delivery
 * details, so they are never to be cached.
 */
@RestController
@Validated
public class IntegrationOrderController {

    public record StatusRequest(@NotNull(message = "Order status is required") OrderStatus status,
                                OrderStatus expectedStatus) {
    }

    private final IntegrationOrderService orders;

    public IntegrationOrderController(IntegrationOrderService orders) {
        this.orders = orders;
    }

    /** What changed after {@code cursor} (or after {@code since}, or from the beginning). */
    @GetMapping("/api/integrations/v1/orders/changes")
    public ResponseEntity<IntegrationOrderService.OrderPage> changes(
            @AuthenticationPrincipal IntegrationPrincipal principal, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String since, @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orders.changes(principal, cursor, since, limit));
    }

    @GetMapping("/api/integrations/v1/orders/{orderId}")
    public ResponseEntity<IntegrationOrderService.OrderView> get(@AuthenticationPrincipal IntegrationPrincipal principal,
                                                                 @PathVariable @Positive long orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(orders.get(principal, orderId));
    }

    /** 200: moved (or already there). 409 with the same body shape: not in the expected status. */
    @PatchMapping("/api/integrations/v1/orders/{orderId}/status")
    public ResponseEntity<IntegrationOrderService.StatusResult> status(
            @AuthenticationPrincipal IntegrationPrincipal principal, @PathVariable @Positive long orderId,
            @Valid @RequestBody StatusRequest request) {
        IntegrationOrderService.StatusResult result =
                orders.setStatus(principal, orderId, request.status(), request.expectedStatus());
        return ResponseEntity.status(result.applied() ? HttpStatus.OK : HttpStatus.CONFLICT)
                .cacheControl(CacheControl.noStore()).body(result);
    }
}
