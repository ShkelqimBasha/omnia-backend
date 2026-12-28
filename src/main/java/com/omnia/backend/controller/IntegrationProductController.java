package com.omnia.backend.controller;

import com.omnia.backend.dto.request.ProductRequest;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.service.impl.IntegrationProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Integration API, version 1: the products of the token's shop, named by the outside system's own
 * identifier. The body of a product is the one the app sends (see {@link ProductRequest}).
 */
@RestController
@Validated
public class IntegrationProductController {

    public record LinkRequest(@NotBlank String externalId) {
    }

    private final IntegrationProductService products;

    public IntegrationProductController(IntegrationProductService products) {
        this.products = products;
    }

    /** Creates the product the first time (201) and updates it every time after (200). */
    @PutMapping("/api/integrations/v1/products/{externalId}")
    public ResponseEntity<IntegrationProductService.ProductView> upsert(
            @AuthenticationPrincipal IntegrationPrincipal principal, @PathVariable String externalId,
            @Valid @RequestBody ProductRequest request) {
        IntegrationProductService.Upserted result = products.upsert(principal, externalId, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.product());
    }

    @GetMapping("/api/integrations/v1/products/{externalId}")
    public IntegrationProductService.ProductView get(@AuthenticationPrincipal IntegrationPrincipal principal,
                                                     @PathVariable String externalId) {
        return products.get(principal, externalId);
    }

    /**
     * Sets stock, checked against the stock the caller expects. 200: applied. 409 with the same
     * body shape: an expected value was wrong, nothing changed, the body shows the real stock.
     */
    @PutMapping("/api/integrations/v1/products/{externalId}/stock")
    public ResponseEntity<IntegrationProductService.StockResult> stock(
            @AuthenticationPrincipal IntegrationPrincipal principal, @PathVariable String externalId,
            @RequestBody IntegrationProductService.StockRequest request) {
        IntegrationProductService.StockResult result = products.setStock(principal, externalId, request);
        return ResponseEntity.status(result.applied() ? HttpStatus.OK : HttpStatus.CONFLICT).body(result);
    }

    @GetMapping("/api/integrations/v1/products")
    public IntegrationProductService.ProductPage list(@AuthenticationPrincipal IntegrationPrincipal principal,
                                                      @RequestParam(defaultValue = "0") int page,
                                                      @RequestParam(defaultValue = "50") int size,
                                                      @RequestParam(required = false) Boolean linked) {
        return products.list(principal, page, size, linked);
    }

    /** Gives an existing product of the shop its external id. */
    @PutMapping("/api/integrations/v1/product-links/{productId}")
    public IntegrationProductService.ProductView link(@AuthenticationPrincipal IntegrationPrincipal principal,
                                                      @PathVariable @Positive long productId,
                                                      @Valid @RequestBody LinkRequest request) {
        return products.link(principal, productId, request.externalId());
    }
}
