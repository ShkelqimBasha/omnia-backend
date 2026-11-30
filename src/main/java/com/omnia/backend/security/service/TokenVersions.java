package com.omnia.backend.security.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * The user's token version (users.token_version). Access tokens carry the version they were issued
 * with ("tv") and stop working as soon as it is raised, so logout and a password change end every
 * open session immediately instead of when the 24-hour token expires.
 */
@Component
public class TokenVersions {
    private final JdbcTemplate jdbc;

    public TokenVersions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Current version for the account with this e-mail; null when there is no such account. */
    public Integer current(String email) {
        if (email == null) return null;
        List<Integer> rows = jdbc.queryForList("SELECT token_version FROM users WHERE email=?", Integer.class,
                email.trim().toLowerCase(Locale.ROOT));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Ends every access token issued so far for this user. */
    public void bump(Long userId) {
        if (userId == null) return;
        jdbc.update("UPDATE users SET token_version=token_version+1 WHERE id=?", userId);
    }
}
