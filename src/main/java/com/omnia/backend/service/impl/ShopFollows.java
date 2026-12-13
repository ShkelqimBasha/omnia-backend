package com.omnia.backend.service.impl;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;
import java.util.List;

/**
 * "Ndiq dyqanin": which buyers follow which shops ({@code shop_follows}). A shop can be followed
 * and shown while it is public, the same rule as the public list of sellers
 * ({@code GET /api/organizations/catalog}): its status is ACTIVE. Followers whose account was
 * deleted are not counted. Times are UTC.
 */
@Service
public class ShopFollows {

    public record State(boolean following, long followers) {}

    public record FollowedShop(
            long organizationId,
            String name,
            String logoUrl,
            @JsonInclude(JsonInclude.Include.NON_NULL) String city,
            long productCount,
            String followedAt
    ) {}

    private final JdbcTemplate jdbc;

    public ShopFollows(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Follows a public shop; following it again changes nothing. */
    @Transactional
    public State follow(long userId, long organizationId) {
        requirePublic(organizationId);
        jdbc.update("INSERT IGNORE INTO shop_follows(user_id,organization_id,created_at) VALUES(?,?,UTC_TIMESTAMP(6))",
                userId, organizationId);
        return new State(true, followers(organizationId));
    }

    /** Stops following; also for a shop that is no longer public or was never followed. */
    @Transactional
    public State unfollow(long userId, long organizationId) {
        jdbc.update("DELETE FROM shop_follows WHERE user_id=? AND organization_id=?", userId, organizationId);
        return new State(false, followers(organizationId));
    }

    /** Follower count of a public shop, and whether this user (null: nobody signed in) follows it. */
    @Transactional(readOnly = true)
    public State state(Long userId, long organizationId) {
        requirePublic(organizationId);
        boolean following = userId != null && jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_follows WHERE user_id=? AND organization_id=?",
                Long.class, userId, organizationId) > 0;
        return new State(following, followers(organizationId));
    }

    /** The public shops this user follows, newest follow first. */
    @Transactional(readOnly = true)
    public List<FollowedShop> followedBy(long userId) {
        return jdbc.query("""
                        SELECT o.id, o.name, o.logo_uploaded_file_id, f.created_at,
                               (SELECT a.city FROM seller_applications a
                                 WHERE a.organization_id = o.id AND a.status = 'APPROVED'
                                 ORDER BY a.id DESC LIMIT 1) AS city,
                               (SELECT COUNT(*) FROM products p
                                 WHERE p.organization_id = o.id AND p.status = 'ACTIVE') AS product_count
                        FROM shop_follows f
                        JOIN organizations o ON o.id = f.organization_id
                        WHERE f.user_id = ? AND o.status = 'ACTIVE'
                        ORDER BY f.created_at DESC, o.id DESC
                        """,
                (r, i) -> {
                    Long logo = r.getObject("logo_uploaded_file_id", Long.class);
                    String city = r.getString("city");
                    return new FollowedShop(
                            r.getLong("id"),
                            r.getString("name"),
                            logo == null ? null : "/api/files/" + logo,
                            city == null || city.isBlank() ? null : city,
                            r.getLong("product_count"),
                            r.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC).toString());
                },
                userId);
    }

    /** Account deletion: the user follows nothing any more. */
    @Transactional
    public void forgetUser(long userId) {
        jdbc.update("DELETE FROM shop_follows WHERE user_id=?", userId);
    }

    private long followers(long organizationId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_follows f JOIN users u ON u.id=f.user_id "
                        + "WHERE f.organization_id=? AND u.deleted_at IS NULL",
                Long.class, organizationId);
    }

    private void requirePublic(long organizationId) {
        Long found = jdbc.queryForObject(
                "SELECT COUNT(*) FROM organizations WHERE id=? AND status='ACTIVE'", Long.class, organizationId);
        if (found == null || found == 0) throw new ResourceNotFoundException("Organization not found");
    }
}
