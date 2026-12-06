package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.InvalidRefreshTokenException;
import com.omnia.backend.common.exception.RefreshTokenExpiredException;
import com.omnia.backend.common.exception.RefreshTokenRevokedException;
import com.omnia.backend.config.RefreshTokenProperties;
import com.omnia.backend.entity.RefreshToken;
import com.omnia.backend.entity.User;
import com.omnia.backend.repository.RefreshTokenRepository;
import com.omnia.backend.security.service.SecureTokenService;
import com.omnia.backend.service.interfaces.RefreshTokenService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@Transactional
public class RefreshTokenServiceImpl
        implements RefreshTokenService {

    private static final int MAX_TOKEN_LENGTH = 512;

    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenProperties properties;
    private final Clock clock;
    private final SecureTokenService secureTokenService;

    public RefreshTokenServiceImpl(
            RefreshTokenRepository refreshTokenRepository,
            RefreshTokenProperties properties,
            Clock clock,
            SecureTokenService secureTokenService
    ) {
        this.refreshTokenRepository =
                refreshTokenRepository;
        this.properties = properties;
        this.clock = clock;
        this.secureTokenService = secureTokenService;
    }

    @Override
    public String createRefreshToken(User user) {
        if (user == null || user.getId() == null) {
            throw new IllegalArgumentException(
                    "User must not be null and must have a valid ID"
            );
        }

        // Every device keeps its own refresh token: signing in on the phone no longer signs the
        // computer out. Only the oldest are dropped once a user has more than MAX_SESSIONS.
        java.util.List<RefreshToken> active =
                refreshTokenRepository.findByUser_IdAndRevokedFalseOrderByIdDesc(user.getId());
        if (active != null) {
            for (int i = MAX_SESSIONS - 1; i < active.size(); i++) {
                active.get(i).setRevoked(true);
                refreshTokenRepository.save(active.get(i));
            }
        }

        String rawToken =
                secureTokenService.generateToken();

        RefreshToken refreshToken =
                RefreshToken.builder()
                        .user(user)
                        .tokenHash(
                                secureTokenService.hashToken(
                                        rawToken
                                )
                        )
                        .expiresAt(
                                currentDateTime().plus(
                                        properties.lifetime()
                                )
                        )
                        .revoked(false)
                        .build();

        refreshTokenRepository.save(refreshToken);

        return rawToken;
    }

    @Override
    @Transactional(readOnly = true)
    public RefreshToken verifyRefreshToken(
            String rawToken
    ) {
        validateTokenValue(rawToken);

        String tokenHash =
                secureTokenService.hashToken(rawToken);

        RefreshToken refreshToken =
                refreshTokenRepository
                        .findByTokenHash(tokenHash)
                        .orElseThrow(() ->
                                new InvalidRefreshTokenException(
                                        "Invalid refresh token"
                                )
                        );

        if (Boolean.TRUE.equals(
                refreshToken.getRevoked()
        ) && !justRotated(refreshToken)) {
            throw new RefreshTokenRevokedException(
                    "Refresh token has been revoked"
            );
        }

        if (!refreshToken.getExpiresAt()
                .isAfter(currentDateTime())) {
            throw new RefreshTokenExpiredException(
                    "Refresh token has expired"
            );
        }

        return refreshToken;
    }

    @Override
    public void revokeToken(String rawToken) {
        validateTokenValue(rawToken);

        String tokenHash =
                secureTokenService.hashToken(rawToken);

        RefreshToken refreshToken =
                refreshTokenRepository
                        .findByTokenHash(tokenHash)
                        .orElseThrow(() ->
                                new InvalidRefreshTokenException(
                                        "Invalid refresh token"
                                )
                        );

        if (!Boolean.TRUE.equals(
                refreshToken.getRevoked()
        )) {
            refreshToken.setRevoked(true);
            refreshTokenRepository.save(refreshToken);
        }
        // Logout: the access token in use stops working now, not when it expires.
        if (tokenVersions != null && refreshToken.getUser() != null)
            tokenVersions.bump(refreshToken.getUser().getId());
    }

    /** Devices a user may stay signed in on at once. */
    static final int MAX_SESSIONS = 10;

    /** How long a token that was just replaced is still accepted (parallel renewals). */
    static final java.time.Duration ROTATION_GRACE = java.time.Duration.ofSeconds(60);

    private boolean justRotated(RefreshToken token) {
        return token.getRotatedAt() != null
                && token.getRotatedAt().plus(ROTATION_GRACE).isAfter(currentDateTime());
    }

    @Override
    public void markRotated(RefreshToken token) {
        if (token == null || Boolean.TRUE.equals(token.getRevoked())) return;
        token.setRevoked(true);
        token.setRotatedAt(currentDateTime());
        refreshTokenRepository.save(token);
    }

    private com.omnia.backend.security.service.TokenVersions tokenVersions;

    /** Optional so plain unit tests keep their constructor. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTokenVersions(com.omnia.backend.security.service.TokenVersions tokenVersions) {
        this.tokenVersions = tokenVersions;
    }

    @Override
    public void revokeAllUserTokens(Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException(
                    "User ID must not be null"
            );
        }

        refreshTokenRepository
                .revokeAllActiveTokensByUserId(userId);
        // Access tokens too: password change/reset, account deletion, admin block or role change.
        if (tokenVersions != null) tokenVersions.bump(userId);
        // And the devices that skip the two-step code: they must enter it again.
        if (trustedDevices != null) trustedDevices.forgetAll(userId);
    }

    private com.omnia.backend.security.twofactor.TrustedDevices trustedDevices;

    /** Optional so plain unit tests keep their constructor. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTrustedDevices(com.omnia.backend.security.twofactor.TrustedDevices trustedDevices) {
        this.trustedDevices = trustedDevices;
    }

    @Override
    public int deleteExpiredOrRevokedTokens() {
        return refreshTokenRepository
                .deleteExpiredOrRevokedTokens(
                        currentDateTime(),
                        currentDateTime().minus(ROTATION_GRACE)
                );
    }

    private void validateTokenValue(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidRefreshTokenException(
                    "Refresh token must not be blank"
            );
        }

        if (token.length() > MAX_TOKEN_LENGTH) {
            throw new InvalidRefreshTokenException(
                    "Refresh token is too long"
            );
        }
    }

    private LocalDateTime currentDateTime() {
        return LocalDateTime.ofInstant(
                clock.instant(),
                clock.getZone()
        );
    }
}