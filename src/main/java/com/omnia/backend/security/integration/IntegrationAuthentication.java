package com.omnia.backend.security.integration;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

/**
 * The authentication of a request made with an integration token. Its only authority is
 * ROLE_INTEGRATION, which opens /api/integrations/** and nothing else.
 */
public class IntegrationAuthentication extends AbstractAuthenticationToken {

    public static final String ROLE = "INTEGRATION";

    private final IntegrationPrincipal principal;

    public IntegrationAuthentication(IntegrationPrincipal principal) {
        super(List.of(new SimpleGrantedAuthority("ROLE_" + ROLE)));
        this.principal = principal;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public IntegrationPrincipal getPrincipal() {
        return principal;
    }

    @Override
    public String getName() {
        return "integration-token-" + principal.tokenId();
    }
}
