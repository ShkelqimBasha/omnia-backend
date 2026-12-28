package com.omnia.backend.controller;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Integration API, version 1. Every call acts on the one shop of the token that made it: no path
 * or body names a shop, so a token cannot be pointed at another one.
 */
@RestController
public class IntegrationShopController {

    public record ShopView(long id, String name, String slug, String status, List<String> scopes) {
    }

    private final JdbcTemplate jdbc;

    public IntegrationShopController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Which shop this token is for and what it may do. The first call a client makes. */
    @GetMapping("/api/integrations/v1/shop")
    public ShopView shop(@AuthenticationPrincipal IntegrationPrincipal principal) {
        return jdbc.query("SELECT id, name, slug, status FROM organizations WHERE id=?",
                        (r, i) -> new ShopView(r.getLong("id"), r.getString("name"), r.getString("slug"),
                                r.getString("status"),
                                principal.scopes().stream().map(Enum::name).sorted().toList()),
                        principal.organizationId())
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Organization not found"));
    }
}
