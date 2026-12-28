package com.omnia.backend.controller;

import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.service.impl.IntegrationProductImageService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Integration API, version 1: the photos of a product of the token's shop. */
@RestController
@Validated
public class IntegrationProductImageController {

    public record OrderRequest(@NotEmpty List<@Positive Long> imageIds) {
    }

    private final IntegrationProductImageService images;

    public IntegrationProductImageController(IntegrationProductImageService images) {
        this.images = images;
    }

    /** 201: added. 200: the product already has this exact picture, nothing was added. */
    @PostMapping(value = "/api/integrations/v1/products/{externalId}/images",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<IntegrationProductImageService.ImageView> upload(
            @AuthenticationPrincipal IntegrationPrincipal principal, @PathVariable String externalId,
            @RequestPart(value = "file", required = false) MultipartFile file) {
        IntegrationProductImageService.Uploaded result = images.upload(principal, externalId, file);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.image());
    }

    @GetMapping("/api/integrations/v1/products/{externalId}/images")
    public List<IntegrationProductImageService.ImageView> list(@AuthenticationPrincipal IntegrationPrincipal principal,
                                                               @PathVariable String externalId) {
        return images.list(principal, externalId);
    }

    @PutMapping("/api/integrations/v1/products/{externalId}/images/order")
    public List<IntegrationProductImageService.ImageView> reorder(
            @AuthenticationPrincipal IntegrationPrincipal principal, @PathVariable String externalId,
            @Valid @RequestBody OrderRequest request) {
        return images.reorder(principal, externalId, request.imageIds());
    }

    @DeleteMapping("/api/integrations/v1/products/{externalId}/images/{imageId}")
    public ResponseEntity<Void> remove(@AuthenticationPrincipal IntegrationPrincipal principal,
                                       @PathVariable String externalId, @PathVariable @Positive long imageId) {
        images.remove(principal, externalId, imageId);
        return ResponseEntity.noContent().build();
    }
}
