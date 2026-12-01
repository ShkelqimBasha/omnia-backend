package com.omnia.backend.security.device;

import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.OrganizationMember;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrganizationMemberRole;
import com.omnia.backend.enums.OrganizationMemberStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.integration.AbstractIntegrationTest;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.service.interfaces.EmailService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Transactional
class LoginDevicesIntegrationTest extends AbstractIntegrationTest {

    private static final String LAPTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String PHONE = "Dalvik/2.1.0 (Linux; U; Android 14; SM-S908N Build/UP1A)";

    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;

    private EmailService email;
    private LoginDevices devices;

    private Role role(String name) {
        var rows = em.createQuery("select r from Role r where r.name=:n", Role.class).setParameter("n", name).getResultList();
        if (!rows.isEmpty()) return rows.get(0);
        Role r = Role.builder().name(name).build();
        em.persist(r);
        return r;
    }

    private User user(String roleName) {
        String id = "dev" + UUID.randomUUID().toString().replace("-", "");
        User u = User.builder().role(role(roleName)).username(id).email(id + "@example.test").firstName("Test")
                .passwordHash("unused").emailVerified(true).status(UserStatus.ACTIVE).build();
        em.persist(u);
        em.flush();
        return u;
    }

    @BeforeEach
    void setUp() {
        email = mock(EmailService.class);
        devices = new LoginDevices(jdbc, users, email, Clock.systemUTC());
    }

    @Test
    void anAdminIsToldAboutASecondDeviceButNotTheFirstOrAKnownOne() {
        User admin = user("SUPER_ADMIN");

        assertFalse(devices.seen(admin.getEmail(), null, LAPTOP), "the first device is the baseline");
        assertFalse(devices.seen(admin.getEmail(), null, LAPTOP.replace("131.0.0.0", "132.0.0.0")), "a browser update is the same device");
        verify(email, never()).sendNewDeviceLoginEmail(any(), any(), any(), any());

        assertTrue(devices.seen(admin.getEmail(), null, PHONE));
        verify(email).sendNewDeviceLoginEmail(eq(admin.getEmail()), eq("Test"), eq("Aplikacioni Omnia në Android"), any());

        assertFalse(devices.seen(admin.getEmail(), null, PHONE), "now known");
        verify(email, times(1)).sendNewDeviceLoginEmail(any(), any(), any(), any());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM login_devices WHERE user_id=?", Integer.class, admin.getId()));
    }

    @Test
    void aShopOwnerIsToldButAPlainBuyerIsNot() {
        User owner = user("USER");
        User buyer = user("USER");
        Organization org = Organization.builder().name("dev-" + UUID.randomUUID()).slug("dev-" + UUID.randomUUID())
                .status(OrganizationStatus.ACTIVE).build();
        em.persist(org);
        em.persist(OrganizationMember.builder().organization(org).user(owner)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        em.flush();

        devices.seen(owner.getEmail(), null, LAPTOP);
        devices.seen(buyer.getEmail(), null, LAPTOP);
        assertTrue(devices.seen(owner.getEmail(), null, PHONE));
        assertFalse(devices.seen(buyer.getEmail(), null, PHONE));

        verify(email).sendNewDeviceLoginEmail(eq(owner.getEmail()), any(), any(), any());
        verify(email, never()).sendNewDeviceLoginEmail(eq(buyer.getEmail()), any(), any(), any());
    }

    @Test
    void theBrowserIdFromTheWebTellsTwoBrowsersApartAndAMailFailureDoesNotBreakSignIn() {
        User admin = user("ADMIN");
        doThrow(new IllegalStateException("smtp down")).when(email).sendNewDeviceLoginEmail(any(), any(), any(), any());

        devices.seen(admin.getEmail(), "browser-id-aaaaaaaaaaaaaaaa", LAPTOP);
        // Same browser type, another browser: new device; the failed e-mail is swallowed.
        assertTrue(devices.seen(admin.getEmail(), "browser-id-bbbbbbbbbbbbbbbb", LAPTOP));
        assertFalse(devices.seen(admin.getEmail(), "browser-id-bbbbbbbbbbbbbbbb", LAPTOP));
        assertFalse(devices.seen("nobody@example.test", null, LAPTOP));
    }
}
