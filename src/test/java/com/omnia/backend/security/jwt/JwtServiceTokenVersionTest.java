package com.omnia.backend.security.jwt;

import com.omnia.backend.security.service.TokenVersions;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JwtServiceTokenVersionTest {
    private static final String SECRET = "TestOnlyJwtSecretKeyThatIsLongEnoughForHs256Signing!!";
    private static final String EMAIL = "ana@example.test";

    private JwtService service(TokenVersions versions) {
        JwtService jwt = new JwtService(SECRET, 60_000);
        jwt.setTokenVersions(versions);
        return jwt;
    }

    @Test
    void tokenWorksUntilTheVersionIsRaised() {
        TokenVersions versions = mock(TokenVersions.class);
        when(versions.current(EMAIL)).thenReturn(3);
        JwtService jwt = service(versions);
        String token = jwt.generateToken(EMAIL);
        assertTrue(jwt.isTokenValid(token, EMAIL));

        when(versions.current(EMAIL)).thenReturn(4);   // logout / password change
        assertFalse(jwt.isTokenValid(token, EMAIL));
    }

    @Test
    void tokensFromBeforeTheVersionCountAsVersionZero() {
        // Issued by the previous release, without the "tv" claim.
        String old = Jwts.builder().subject(EMAIL).issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
        TokenVersions versions = mock(TokenVersions.class);
        when(versions.current(EMAIL)).thenReturn(0);
        assertTrue(service(versions).isTokenValid(old, EMAIL));
        when(versions.current(EMAIL)).thenReturn(1);
        assertFalse(service(versions).isTokenValid(old, EMAIL));
    }

    @Test
    void unknownAccountIsRefused() {
        TokenVersions versions = mock(TokenVersions.class);
        when(versions.current(EMAIL)).thenReturn(0);
        JwtService jwt = service(versions);
        String token = jwt.generateToken(EMAIL);
        when(versions.current(EMAIL)).thenReturn(null);
        assertFalse(jwt.isTokenValid(token, EMAIL));
    }

    @Test
    void withoutADatabaseTheOldBehaviourStays() {
        JwtService jwt = new JwtService(SECRET, 60_000);
        assertTrue(jwt.isTokenValid(jwt.generateToken(EMAIL), EMAIL));
    }
}
