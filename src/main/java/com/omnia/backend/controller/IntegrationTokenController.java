package com.omnia.backend.controller;

import com.omnia.backend.security.integration.IntegrationScope;
import com.omnia.backend.service.impl.IntegrationTokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/** A shop's owner manages the tokens of outside systems. These calls need the owner's own sign-in. */
@RestController
@Validated
public class IntegrationTokenController {

    public record CreateRequest(@NotBlank @Size(max = 80) String name, @NotEmpty Set<IntegrationScope> scopes) {
    }

    private final IntegrationTokenService tokens;

    public IntegrationTokenController(IntegrationTokenService tokens) {
        this.tokens = tokens;
    }

    @GetMapping("/api/organizations/{organizationId}/integration-tokens")
    public List<IntegrationTokenService.TokenView> list(@PathVariable @Positive long organizationId) {
        return tokens.list(organizationId);
    }

    /** The response carries the raw token, once: it must not be cached anywhere. */
    @PostMapping("/api/organizations/{organizationId}/integration-tokens")
    public ResponseEntity<IntegrationTokenService.CreatedToken> create(@PathVariable @Positive long organizationId,
                                                                       @Valid @RequestBody CreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(tokens.create(organizationId, request.name(), request.scopes()));
    }

    @DeleteMapping("/api/organizations/{organizationId}/integration-tokens/{tokenId}")
    public ResponseEntity<Void> revoke(@PathVariable @Positive long organizationId,
                                       @PathVariable @Positive long tokenId) {
        tokens.revoke(organizationId, tokenId);
        return ResponseEntity.noContent().build();
    }
}
