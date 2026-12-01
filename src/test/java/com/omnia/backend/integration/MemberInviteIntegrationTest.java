package com.omnia.backend.integration;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.service.impl.MemberInviteService;
import com.omnia.backend.service.impl.NotificationInbox;
import com.omnia.backend.service.impl.NotificationWriter;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Transactional
class MemberInviteIntegrationTest extends AbstractIntegrationTest {

    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired NotificationWriter writer;

    private CurrentUserService current;
    private OrganizationAccessService access;
    private MemberInviteService invites;
    private NotificationInbox inbox;
    private User owner, invited, stranger;
    private Organization org;

    private Role role(String name) {
        var rows = em.createQuery("select r from Role r where r.name=:n", Role.class).setParameter("n", name).getResultList();
        if (!rows.isEmpty()) return rows.get(0);
        Role r = Role.builder().name(name).build();
        em.persist(r);
        return r;
    }

    private User user() {
        String id = "inv" + UUID.randomUUID().toString().replace("-", "");
        User u = User.builder().role(role("USER")).username(id).email(id + "@example.test").firstName("Test")
                .passwordHash("unused").emailVerified(true).status(UserStatus.ACTIVE).build();
        em.persist(u);
        return u;
    }

    private void as(User u) {
        when(current.requireCurrentUser()).thenReturn(u);
        when(current.hasPlatformAdminAccess(u)).thenReturn(false);
    }

    private long invite(User target) {
        jdbc.update("INSERT INTO organization_members(organization_id, user_id, membership_role, status, created_by, invited_at) "
                + "VALUES(?,?,'STAFF','INACTIVE',?,UTC_TIMESTAMP(6))", org.getId(), target.getId(), owner.getId());
        long id = jdbc.queryForObject("SELECT id FROM organization_members WHERE organization_id=? AND user_id=?",
                Long.class, org.getId(), target.getId());
        writer.memberInvite(target.getId(), id, org.getId(), org.getName());
        return id;
    }

    private String status(long memberId) {
        var rows = jdbc.queryForList("SELECT status, invited_at FROM organization_members WHERE id=?", memberId);
        return rows.isEmpty() ? "GONE" : rows.get(0).get("status") + (rows.get(0).get("invited_at") == null ? "" : "+INVITED");
    }

    @BeforeEach
    void setUp() {
        current = mock(CurrentUserService.class);
        access = mock(OrganizationAccessService.class);
        invites = new MemberInviteService(jdbc, current, access);
        inbox = new NotificationInbox(jdbc, current, em);
        owner = user();
        invited = user();
        stranger = user();
        org = Organization.builder().name("inv-" + UUID.randomUUID()).slug("inv-" + UUID.randomUUID())
                .status(OrganizationStatus.ACTIVE).build();
        em.persist(org);
        em.flush();
    }

    @Test
    void theInvitedUserSeesTheInvitationAndAcceptingMakesThemAMember() {
        long id = invite(invited);
        assertEquals("INACTIVE+INVITED", status(id));

        as(invited);
        var mine = invites.mine();
        assertEquals(1, mine.size());
        assertEquals(org.getName(), mine.get(0).organizationName());
        assertEquals("STAFF", mine.get(0).role());
        // The notification is theirs, and only while the invitation is open.
        assertEquals(1, inbox.list("all", 0).items().stream().filter(n -> n.kind().equals("MEMBER_INVITE")).count());

        invites.accept(id);
        assertEquals("ACTIVE", status(id));
        assertTrue(invites.mine().isEmpty());
        assertEquals(0, inbox.list("all", 0).items().stream().filter(n -> n.kind().equals("MEMBER_INVITE")).count());
    }

    @Test
    void nobodyElseCanAnswerAnInvitation() {
        long id = invite(invited);
        as(stranger);
        assertTrue(invites.mine().isEmpty());
        assertThrows(ResourceNotFoundException.class, () -> invites.accept(id));
        assertThrows(ResourceNotFoundException.class, () -> invites.decline(id));
        assertEquals(0, inbox.list("all", 0).items().size());
        assertEquals("INACTIVE+INVITED", status(id));
    }

    @Test
    void decliningRemovesTheInvitationSoTheCompanyCanAskAgain() {
        long id = invite(invited);
        as(invited);
        invites.decline(id);
        assertEquals("GONE", status(id));
        assertThrows(ResourceNotFoundException.class, () -> invites.accept(id));
    }

    @Test
    void aSuspendedCompanyCannotBeJoinedAndAnUnverifiedUserCannotAccept() {
        long id = invite(invited);
        as(invited);
        jdbc.update("UPDATE organizations SET status='SUSPENDED' WHERE id=?", org.getId());
        assertTrue(invites.mine().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> invites.accept(id));
        jdbc.update("UPDATE organizations SET status='ACTIVE' WHERE id=?", org.getId());
        invited.setEmailVerified(false);
        assertThrows(IllegalArgumentException.class, () -> invites.accept(id));
        assertEquals("INACTIVE+INVITED", status(id));
    }

    @Test
    void theCompanyCanTakeAnOpenInvitationBackButNotRemoveARealMember() {
        long id = invite(invited);
        as(owner);
        invites.cancel(org.getId(), id);
        assertEquals("GONE", status(id));

        long accepted = invite(stranger);
        as(stranger);
        invites.accept(accepted);
        as(owner);
        assertThrows(ResourceNotFoundException.class, () -> invites.cancel(org.getId(), accepted));
        assertEquals("ACTIVE", status(accepted));

        doThrow(new AccessDeniedException("denied")).when(access).requireCanManageMembers(org.getId());
        assertThrows(AccessDeniedException.class, () -> invites.cancel(org.getId(), accepted));
    }
}
