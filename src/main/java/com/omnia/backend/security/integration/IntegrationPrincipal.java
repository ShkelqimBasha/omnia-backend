package com.omnia.backend.security.integration;

import org.springframework.security.access.AccessDeniedException;

import java.util.Set;

/** An outside system acting for one shop, with the scopes of the token it presented. It is not a user. */
public record IntegrationPrincipal(long tokenId, long organizationId, Set<IntegrationScope> scopes) {

    public IntegrationPrincipal {
        scopes = Set.copyOf(scopes);
    }

    public void require(IntegrationScope scope) {
        if (!scopes.contains(scope)) {
            throw new AccessDeniedException("This token does not have the scope " + scope.name());
        }
    }
}
