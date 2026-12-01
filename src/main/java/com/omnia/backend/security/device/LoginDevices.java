package com.omnia.backend.security.device;

import com.omnia.backend.entity.User;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.service.interfaces.EmailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Remembers the devices each user signs in from and e-mails admins and shop managers when their
 * account is used from a device it has not seen. The first device of a user is only recorded.
 */
@Service
public class LoginDevices {

    private static final Logger log = LoggerFactory.getLogger(LoginDevices.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final ZoneId TIRANA = ZoneId.of("Europe/Tirane");

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final EmailService email;
    private final Clock clock;

    public LoginDevices(JdbcTemplate jdbc, UserRepository users, EmailService email, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.email = email;
        this.clock = clock;
    }

    /** Called after a successful sign-in. @return true when a new-device e-mail was due. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean seen(String userEmail, String deviceId, String userAgent) {
        User user = users.findByEmail(userEmail).orElse(null);
        if (user == null) return false;
        long userId = user.getId();
        String hash = DeviceLabel.hash(userId, DeviceLabel.key(deviceId, userAgent));
        String label = DeviceLabel.name(userAgent);
        LocalDateTime now = LocalDateTime.now(clock);
        if (jdbc.update("UPDATE login_devices SET last_seen=? WHERE user_id=? AND device_hash=?", now, userId, hash) > 0) {
            return false;
        }
        Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM login_devices WHERE user_id=?", Integer.class, userId);
        jdbc.update("INSERT INTO login_devices(user_id, device_hash, label, first_seen, last_seen) VALUES(?,?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE last_seen=VALUES(last_seen)", userId, hash, label, now, now);
        // The first device after this feature went live is the baseline, not news.
        if (known == null || known == 0 || !privileged(userId)) return false;
        try {
            email.sendNewDeviceLoginEmail(user.getEmail(), user.getFirstName(), label,
                    clock.instant().atZone(TIRANA).format(WHEN));
        } catch (RuntimeException mailDown) {
            log.warn("New-device e-mail not sent for user {}: {}", userId, mailDown.getClass().getSimpleName());
        }
        return true;
    }

    /** Platform admins, and owners/admins of an active company. */
    private boolean privileged(long userId) {
        Integer n = jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM users u JOIN roles r ON r.id=u.role_id
                         WHERE u.id=? AND r.name IN ('ADMIN','SUPER_ADMIN'))
                     + (SELECT COUNT(*) FROM organization_members m JOIN organizations g ON g.id=m.organization_id
                         WHERE m.user_id=? AND m.status='ACTIVE' AND m.membership_role IN ('OWNER','ADMIN')
                           AND g.status='ACTIVE')""", Integer.class, userId, userId);
        return n != null && n > 0;
    }
}
