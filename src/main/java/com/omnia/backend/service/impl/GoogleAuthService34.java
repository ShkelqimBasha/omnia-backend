package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.InvalidCredentialsException;
import com.omnia.backend.common.exception.ResourceAlreadyExistsException;
import com.omnia.backend.dto.response.AuthResponse;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.jwt.JwtService;
import com.omnia.backend.service.interfaces.RefreshTokenService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.UUID;

@Service
public class GoogleAuthService34 {
    private final GoogleTokenVerifier34 verifier;
    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwords;
    private final JwtService jwt;
    private final RefreshTokenService refresh;
    private com.omnia.backend.security.twofactor.TwoFactorService twoFactor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTwoFactor(com.omnia.backend.security.twofactor.TwoFactorService twoFactor) {
        this.twoFactor = twoFactor;
    }
    private NotificationWriter notificationWriter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotificationWriter(NotificationWriter notificationWriter) {
        this.notificationWriter = notificationWriter;
    }

    /**
     * The Google name as a username ("cimi"); when it is taken, the first free "cimi2", "cimi3"...
     * A random suffix only as the last resort: the username is shown on the site and in reviews.
     */
    String freeUsername(String label) {
        if (!users.existsByUsername(label)) return label;
        for (int n = 2; n <= 50; n++) {
            if (!users.existsByUsername(label + n)) return label + n;
        }
        return label + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    public GoogleAuthService34(GoogleTokenVerifier34 verifier, UserRepository users,
            RoleRepository roles, PasswordEncoder passwords, JwtService jwt,
            RefreshTokenService refresh) {
        this.verifier=verifier; this.users=users; this.roles=roles;
        this.passwords=passwords; this.jwt=jwt; this.refresh=refresh;
    }
    @Transactional
    public AuthResponse authenticate(String idToken, boolean privacyAccepted) {
        GoogleIdentity34 identity = verifier.verify(idToken);
        User user = users.findByGoogleUid34(identity.uid()).orElse(null);
        if (user == null && users.existsByEmail(identity.email())) {
            // Google has verified this address (verifier requires email_verified). Join the Google identity to the
            // existing Omnia account only when Omnia verified the same address too, the account is active, has no
            // other Google identity, and is not a platform admin (admins keep signing in with their password).
            User existing = users.findByEmail(identity.email()).orElse(null);
            if (existing == null || !linkable(existing))
                throw new ResourceAlreadyExistsException(existing != null && isPlatformAdmin(existing)
                        ? "Llogarite e administratoreve hyjne vetem me email dhe fjalekalim."
                        : "Ky email ka nje llogari Omnia. Hyr me fjalekalimin ekzistues; lidhja me Google kerkon verifikim te vecante.");
            existing.setGoogleUid34(identity.uid());
            user = users.saveAndFlush(existing);
        }
        if (user == null) {
            if (!privacyAccepted)
                throw new ResourceAlreadyExistsException("Per llogari te re, hap Regjistrohu dhe prano politiken e privatesise.");
            String name = identity.name() == null || identity.name().isBlank() ? "Google" : identity.name().trim();
            String label = name.replaceAll("[^A-Za-z0-9._-]+", "_");
            if (label.isBlank() || label.equals("_")) label="google";
            label=label.substring(0,Math.min(70,label.length()));
            user = User.builder().firstName(name.substring(0, Math.min(100,name.length())))
                    .lastName("").username(freeUsername(label))
                    .email(identity.email()).emailVerified(true).status(UserStatus.ACTIVE)
                    .role(roles.findByName("USER").orElseThrow(() -> new IllegalStateException("Default role missing")))
                    .passwordHash(passwords.encode(UUID.randomUUID().toString().replace("-", "")+UUID.randomUUID().toString().replace("-", "")))
                    .googleUid34(identity.uid()).build();
            user = users.saveAndFlush(user);
            // The platform admins hear of a new account, as they do for an e-mail registration.
            if (notificationWriter != null) notificationWriter.user(user);
        }
        if (user.getStatus() != UserStatus.ACTIVE || !Boolean.TRUE.equals(user.getEmailVerified())
                || !user.getEmail().equalsIgnoreCase(identity.email()))
            throw new InvalidCredentialsException("Llogaria nuk mund te perdoret per hyrje me Google.");
        AuthResponse challenge = twoFactor == null ? null : twoFactor.challengeIfEnabled(user);
        if (challenge != null) return challenge;
        return AuthResponse.builder().accessToken(jwt.generateToken(user.getEmail()))
                .refreshToken(refresh.createRefreshToken(user)).message("Login successful").build();
    }

    /** Existing password account that may be joined to the verified Google identity of the same address. */
    static boolean linkable(User user) {
        return user.getStatus() == UserStatus.ACTIVE
                && Boolean.TRUE.equals(user.getEmailVerified())
                && user.getDeletedAt() == null
                && (user.getGoogleUid34() == null || user.getGoogleUid34().isBlank())
                && !isPlatformAdmin(user);
    }

    static boolean isPlatformAdmin(User user) {
        String role = user.getRole() == null ? null : user.getRole().getName();
        return "ADMIN".equals(role) || "SUPER_ADMIN".equals(role);
    }
}
