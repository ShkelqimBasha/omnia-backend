package com.omnia.backend.security.twofactor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

/**
 * Devices that may skip the second sign-in step for a while. After a correct code the user can ask
 * not to be asked again on that device: it gets a random token, valid for {@link #LIFETIME}, and
 * shows it on the next sign-in. The password (or Google) is still needed every time.
 */
@Component
public class TrustedDevices {

    /** Sent by the client on sign-in. */
    public static final String HEADER = "X-Omnia-Trusted-Device";
    public static final Duration LIFETIME = Duration.ofDays(7);
    /** Trusted devices a user may have at once; the oldest are dropped. */
    static final int MAX_PER_USER = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public TrustedDevices(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    TrustedDevices(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Trusts a new device for this user and returns its token (shown to the client once). */
    public String remember(long userId) {
        LocalDateTime now = LocalDateTime.now(clock);
        jdbc.update("DELETE FROM user_two_factor_trusted_device WHERE user_id = ? AND expires_at < ?", userId, now);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("INSERT INTO user_two_factor_trusted_device (user_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, ?)", userId, TwoFactorService.sha256(token), now, now.plus(LIFETIME));
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM user_two_factor_trusted_device WHERE user_id = ? ORDER BY id DESC", Long.class, userId);
        for (Long old : ids.subList(Math.min(MAX_PER_USER, ids.size()), ids.size())) {
            jdbc.update("DELETE FROM user_two_factor_trusted_device WHERE id = ?", old);
        }
        return token;
    }

    /** True when the token belongs to this user and has not expired. */
    public boolean trusted(long userId, String token) {
        if (token == null || token.isBlank() || token.length() > 200) return false;
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_two_factor_trusted_device "
                        + "WHERE user_id = ? AND token_hash = ? AND expires_at > ?",
                Integer.class, userId, TwoFactorService.sha256(token), LocalDateTime.now(clock));
        return count != null && count > 0;
    }

    /** Every device of this user must enter the code again. */
    public void forgetAll(Long userId) {
        if (userId == null) return;
        jdbc.update("DELETE FROM user_two_factor_trusted_device WHERE user_id = ?", userId);
    }
}
