package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.entity.User;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.security.integration.IntegrationScope;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.security.service.SecureTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Integration tokens: a shop's owner issues one for an outside system (a stock or order tool),
 * limited to that shop and to the chosen scopes. Only its SHA-256 hash is stored; the raw token is
 * returned once, by {@link #create}.
 */
@Service
public class IntegrationTokenService {

    /** Start of every raw token, so one is recognizable in a configuration file or a leak scan. */
    public static final String PREFIX = "omk_";
    public static final int MAX_ACTIVE_PER_SHOP = 5;

    private static final Logger log = LoggerFactory.getLogger(IntegrationTokenService.class);
    private static final int SHOWN_PREFIX_LENGTH = PREFIX.length() + 6;
    /** last_used_at is refreshed at most this often, so a busy client does not write on every request. */
    private static final int LAST_USED_STEP_SECONDS = 60;

    public record TokenView(long id, String name, String tokenPrefix, List<String> scopes, String createdAt,
                            String lastUsedAt, String revokedAt) {
    }

    /** {@code token} is the raw value: shown to the owner now and never again. */
    public record CreatedToken(TokenView info, String token) {
    }

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final OrganizationAccessService access;
    private final SecureTokenService secure;

    public IntegrationTokenService(JdbcTemplate jdbc, CurrentUserService current, OrganizationAccessService access,
                                   SecureTokenService secure) {
        this.jdbc = jdbc;
        this.current = current;
        this.access = access;
        this.secure = secure;
    }

    @Transactional
    public CreatedToken create(long organizationId, String name, Set<IntegrationScope> scopes) {
        access.requireCanManageMembers(organizationId);
        User me = current.requireCurrentUser();
        if (scopes == null || scopes.isEmpty()) {
            throw new IllegalArgumentException("Zgjidh të paktën një leje për çelësin.");
        }
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > 80) {
            throw new IllegalArgumentException("Emri i çelësit duhet të ketë 1 deri në 80 shkronja.");
        }
        // The shop row is locked, so two requests at once cannot both pass the limit.
        List<String> status = jdbc.queryForList("SELECT status FROM organizations WHERE id=? FOR UPDATE",
                String.class, organizationId);
        if (status.isEmpty()) {
            throw new ResourceNotFoundException("Organization not found");
        }
        if (!"ACTIVE".equals(status.get(0))) {
            throw new IllegalArgumentException("Kjo kompani nuk është aktive.");
        }
        Integer active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM integration_tokens WHERE organization_id=? AND revoked_at IS NULL",
                Integer.class, organizationId);
        if (active != null && active >= MAX_ACTIVE_PER_SHOP) {
            throw new IllegalArgumentException("Një kompani mund të ketë deri në " + MAX_ACTIVE_PER_SHOP
                    + " çelësa aktivë. Revoko një para se të krijosh tjetër.");
        }

        String raw = PREFIX + secure.generateToken();
        String scopeText = EnumSet.copyOf(scopes).stream().map(Enum::name).collect(Collectors.joining(","));
        jdbc.update("""
                INSERT INTO integration_tokens(organization_id, name, token_prefix, token_hash, scopes, created_by, created_at)
                VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(6))""",
                organizationId, cleanName, raw.substring(0, SHOWN_PREFIX_LENGTH), secure.hashToken(raw), scopeText,
                me.getId());
        Long id = jdbc.queryForObject("SELECT id FROM integration_tokens WHERE token_hash=?", Long.class,
                secure.hashToken(raw));
        log.info("Integration token {} created for organization {} by user {} with scopes {}", id, organizationId,
                me.getId(), scopeText);
        return new CreatedToken(one(organizationId, id), raw);
    }

    /** The shop's tokens, newest first, revoked ones included. Never the raw values or their hashes. */
    @Transactional(readOnly = true)
    public List<TokenView> list(long organizationId) {
        access.requireCanManageMembers(organizationId);
        return jdbc.query(SELECT + " WHERE organization_id=? ORDER BY id DESC", IntegrationTokenService::view,
                organizationId);
    }

    /** Revoking is immediate and final. Revoking again changes nothing. */
    @Transactional
    public void revoke(long organizationId, long tokenId) {
        access.requireCanManageMembers(organizationId);
        User me = current.requireCurrentUser();
        one(organizationId, tokenId);
        int changed = jdbc.update("""
                UPDATE integration_tokens SET revoked_at=UTC_TIMESTAMP(6), revoked_by=?
                 WHERE id=? AND organization_id=? AND revoked_at IS NULL""", me.getId(), tokenId, organizationId);
        if (changed > 0) {
            log.info("Integration token {} of organization {} revoked by user {}", tokenId, organizationId,
                    me.getId());
        }
    }

    /**
     * Who a raw token is, if it is valid now: not revoked, and its shop ACTIVE. Called for every
     * integration request, so a revoked token or a suspended shop stops working at once.
     */
    @Transactional
    public Optional<IntegrationPrincipal> authenticate(String raw) {
        if (raw == null || !raw.startsWith(PREFIX) || raw.length() > 200) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT t.id, t.organization_id, t.scopes,
                       (t.last_used_at IS NULL OR t.last_used_at < UTC_TIMESTAMP(6) - INTERVAL ? SECOND) AS stale
                  FROM integration_tokens t
                  JOIN organizations g ON g.id=t.organization_id
                 WHERE t.token_hash=? AND t.revoked_at IS NULL AND g.status='ACTIVE'""",
                LAST_USED_STEP_SECONDS, secure.hashToken(raw));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = rows.get(0);
        long id = ((Number) row.get("id")).longValue();
        if (((Number) row.get("stale")).intValue() == 1) {
            jdbc.update("UPDATE integration_tokens SET last_used_at=UTC_TIMESTAMP(6) WHERE id=?", id);
        }
        return Optional.of(new IntegrationPrincipal(id, ((Number) row.get("organization_id")).longValue(),
                parse((String) row.get("scopes"))));
    }

    private static final String SELECT =
            "SELECT id, name, token_prefix, scopes, created_at, last_used_at, revoked_at FROM integration_tokens";

    private TokenView one(long organizationId, long tokenId) {
        return jdbc.query(SELECT + " WHERE id=? AND organization_id=?", IntegrationTokenService::view, tokenId,
                        organizationId)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Token not found"));
    }

    private static TokenView view(java.sql.ResultSet r, int i) throws java.sql.SQLException {
        return new TokenView(r.getLong("id"), r.getString("name"), r.getString("token_prefix"),
                parse(r.getString("scopes")).stream().map(Enum::name).sorted().toList(),
                text(r.getTimestamp("created_at")), text(r.getTimestamp("last_used_at")),
                text(r.getTimestamp("revoked_at")));
    }

    private static String text(Timestamp at) {
        return at == null ? null : at.toLocalDateTime().toString();
    }

    /** Scope names this version does not know are dropped, never guessed. */
    private static Set<IntegrationScope> parse(String scopes) {
        Set<IntegrationScope> result = EnumSet.noneOf(IntegrationScope.class);
        Arrays.stream(scopes.split(",")).map(String::trim).forEach(name -> {
            for (IntegrationScope scope : IntegrationScope.values()) {
                if (scope.name().equals(name)) {
                    result.add(scope);
                }
            }
        });
        return result;
    }
}
