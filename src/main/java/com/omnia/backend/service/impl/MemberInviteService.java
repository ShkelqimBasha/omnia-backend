package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

/**
 * Company invitations. A company can no longer make someone a member by itself: adding an existing
 * user creates an invitation (an INACTIVE member row with invited_at set) that the user accepts or
 * declines from their account.
 */
@Service
public class MemberInviteService {

    public record InviteView(long id, long organizationId, String organizationName, String role,
                             String invitedBy, String invitedAt) {
    }

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final OrganizationAccessService access;

    public MemberInviteService(JdbcTemplate jdbc, CurrentUserService current, OrganizationAccessService access) {
        this.jdbc = jdbc;
        this.current = current;
        this.access = access;
    }

    /** The signed-in user's open invitations from active companies. */
    @Transactional(readOnly = true)
    public List<InviteView> mine() {
        User me = current.requireCurrentUser();
        return jdbc.query("""
                SELECT m.id, g.id AS org_id, g.name AS org_name, m.membership_role, m.invited_at,
                       TRIM(CONCAT(COALESCE(b.first_name,''), ' ', COALESCE(b.last_name,''))) AS by_name, b.username AS by_username
                  FROM organization_members m
                  JOIN organizations g ON g.id=m.organization_id
                  LEFT JOIN users b ON b.id=m.created_by
                 WHERE m.user_id=? AND m.invited_at IS NOT NULL AND g.status='ACTIVE'
                 ORDER BY m.invited_at DESC""",
                (r, i) -> {
                    String by = r.getString("by_name");
                    Timestamp at = r.getTimestamp("invited_at");
                    return new InviteView(r.getLong("id"), r.getLong("org_id"), r.getString("org_name"),
                            r.getString("membership_role"),
                            by == null || by.isBlank() ? r.getString("by_username") : by,
                            at == null ? null : at.toLocalDateTime().toString());
                }, me.getId());
    }

    /** The user accepts: the row becomes an ACTIVE membership. */
    @Transactional
    public void accept(long memberId) {
        User me = current.requireCurrentUser();
        if (me.getStatus() != UserStatus.ACTIVE || !Boolean.TRUE.equals(me.getEmailVerified())) {
            throw new IllegalArgumentException("Llogaria duhet të jetë aktive dhe me email të verifikuar.");
        }
        Map<String, Object> invite = own(memberId, me.getId());
        if (!"ACTIVE".equals(invite.get("org_status"))) {
            throw new IllegalArgumentException("Kjo kompani nuk është aktive.");
        }
        jdbc.update("UPDATE organization_members SET status='ACTIVE', invited_at=NULL WHERE id=?", memberId);
    }

    /** The user declines: the invitation is removed, so the company may invite again later. */
    @Transactional
    public void decline(long memberId) {
        User me = current.requireCurrentUser();
        own(memberId, me.getId());
        jdbc.update("DELETE FROM organization_members WHERE id=? AND invited_at IS NOT NULL", memberId);
    }

    /** The company takes an open invitation back. */
    @Transactional
    public void cancel(long organizationId, long memberId) {
        access.requireCanManageMembers(organizationId);
        int removed = jdbc.update(
                "DELETE FROM organization_members WHERE id=? AND organization_id=? AND invited_at IS NOT NULL",
                memberId, organizationId);
        if (removed == 0) throw new ResourceNotFoundException("Ftesa nuk u gjet.");
    }

    private Map<String, Object> own(long memberId, long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT m.id, g.status AS org_status FROM organization_members m
                  JOIN organizations g ON g.id=m.organization_id
                 WHERE m.id=? AND m.user_id=? AND m.invited_at IS NOT NULL FOR UPDATE""", memberId, userId);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Ftesa nuk u gjet.");
        return rows.get(0);
    }
}
