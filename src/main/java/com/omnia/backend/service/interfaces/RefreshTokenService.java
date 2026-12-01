package com.omnia.backend.service.interfaces;

import com.omnia.backend.entity.RefreshToken;
import com.omnia.backend.entity.User;

public interface RefreshTokenService {

    String createRefreshToken(
            User user
    );

    RefreshToken verifyRefreshToken(
            String rawToken
    );

    void revokeToken(
            String rawToken
    );

    void revokeAllUserTokens(
            Long userId
    );

    /**
     * A refresh replaced this token: it stops working, except for a short grace period so that two
     * requests renewing at the same moment both succeed.
     */
    void markRotated(RefreshToken token);

    int deleteExpiredOrRevokedTokens();
}