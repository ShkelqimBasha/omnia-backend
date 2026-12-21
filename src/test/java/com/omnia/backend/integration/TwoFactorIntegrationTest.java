package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.User;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.twofactor.Totp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TwoFactorIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Password123!";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private com.omnia.backend.service.interfaces.RefreshTokenService refreshTokenService;

    @Test
    void setupEnableThenSignInNeedsTheSecondStep() throws Exception {
        User user = createUser();

        JsonNode first = login(user.getEmail());
        assertThat(first.path("twoFactorRequired").asBoolean(false)).isFalse();
        String token = first.path("accessToken").asText();

        mockMvc.perform(get("/api/auth/2fa/status").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        JsonNode setup = json(mockMvc.perform(post("/api/auth/2fa/setup")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String secret = setup.path("secret").asText();
        assertThat(setup.path("otpauthUri").asText()).startsWith("otpauth://totp/Omnia");

        // A wrong code does not turn it on.
        mockMvc.perform(post("/api/auth/2fa/enable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "000000x"))))
                .andExpect(status().isBadRequest());

        String code = Totp.code(secret, Totp.stepAt(System.currentTimeMillis() / 1000));
        JsonNode enabled = json(mockMvc.perform(post("/api/auth/2fa/enable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", code))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(enabled.path("recoveryCodes")).hasSize(10);
        String recovery = enabled.path("recoveryCodes").get(0).asText();

        // Password alone no longer gives tokens.
        JsonNode challenge = login(user.getEmail());
        assertThat(challenge.path("twoFactorRequired").asBoolean()).isTrue();
        assertThat(challenge.path("accessToken").isMissingNode() || challenge.path("accessToken").isNull()).isTrue();
        String challengeToken = challenge.path("challengeToken").asText();

        mockMvc.perform(post("/api/auth/2fa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("challengeToken", challengeToken, "code", "123456"))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/2fa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("challengeToken", challengeToken, "code", recovery.toUpperCase()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty());

        // The challenge and the recovery code each work once.
        mockMvc.perform(post("/api/auth/2fa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("challengeToken", challengeToken, "code", recovery))))
                .andExpect(status().isUnauthorized());
        String second = login(user.getEmail()).path("challengeToken").asText();
        mockMvc.perform(post("/api/auth/2fa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("challengeToken", second, "code", recovery))))
                .andExpect(status().isUnauthorized());

        // Turning it off needs a code; afterwards the password alone signs in again.
        mockMvc.perform(post("/api/auth/2fa/disable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("code", enabled.path("recoveryCodes").get(1).asText()))))
                .andExpect(status().isNoContent());
        assertThat(login(user.getEmail()).path("accessToken").asText()).isNotEmpty();
    }

    @Test
    void aTrustedDeviceSkipsTheCodeUntilTrustIsWithdrawn() throws Exception {
        User user = createUser();
        String token = login(user.getEmail()).path("accessToken").asText();
        String secret = json(mockMvc.perform(post("/api/auth/2fa/setup")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("secret").asText();
        JsonNode enabled = json(mockMvc.perform(post("/api/auth/2fa/enable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code",
                                Totp.code(secret, Totp.stepAt(System.currentTimeMillis() / 1000))))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        // Without rememberDevice the answer carries no device token.
        JsonNode plain = verify(login(user.getEmail()).path("challengeToken").asText(),
                enabled.path("recoveryCodes").get(0).asText(), false);
        assertThat(plain.path("accessToken").asText()).isNotEmpty();
        assertThat(plain.path("trustedDeviceToken").asText("")).isEmpty();

        JsonNode trusted = verify(login(user.getEmail()).path("challengeToken").asText(),
                enabled.path("recoveryCodes").get(1).asText(), true);
        String deviceToken = trusted.path("trustedDeviceToken").asText();
        assertThat(deviceToken).hasSizeGreaterThan(30);

        // This device: the password alone gives tokens. Any other device is still asked.
        assertThat(login(user.getEmail(), deviceToken).path("accessToken").asText()).isNotEmpty();
        assertThat(login(user.getEmail()).path("twoFactorRequired").asBoolean()).isTrue();
        assertThat(login(user.getEmail(), "not-the-token").path("twoFactorRequired").asBoolean()).isTrue();

        // Another account cannot use it.
        User other = createUser();
        jdbcTemplate.update("INSERT INTO user_two_factor (user_id, secret, enabled_at, last_used_step, created_at) "
                + "VALUES (?, ?, NOW(6), 0, NOW(6))", other.getId(), Totp.newSecret());
        assertThat(login(other.getEmail(), deviceToken).path("twoFactorRequired").asBoolean()).isTrue();

        // After a week it is asked again.
        jdbcTemplate.update("UPDATE user_two_factor_trusted_device SET expires_at = ? WHERE user_id = ?",
                java.time.LocalDateTime.now(java.time.Clock.systemUTC()).minusMinutes(1), user.getId());
        assertThat(login(user.getEmail(), deviceToken).path("twoFactorRequired").asBoolean()).isTrue();

        // Ending all sessions (password change, reset, admin block) withdraws the trust.
        String again = verify(login(user.getEmail()).path("challengeToken").asText(),
                enabled.path("recoveryCodes").get(2).asText(), true).path("trustedDeviceToken").asText();
        assertThat(login(user.getEmail(), again).path("accessToken").asText()).isNotEmpty();
        refreshTokenService.revokeAllUserTokens(user.getId());
        assertThat(login(user.getEmail(), again).path("twoFactorRequired").asBoolean()).isTrue();
    }

    @Test
    void secretsAreEncryptedAtRestAndLegacyPlaintextRowsAreUpgraded() throws Exception {
        User user = createUser();
        String token = login(user.getEmail()).path("accessToken").asText();

        String secret = json(mockMvc.perform(post("/api/auth/2fa/setup")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("secret").asText();

        String storedAfterSetup = jdbcTemplate.queryForObject(
                "SELECT secret FROM user_two_factor WHERE user_id = ?", String.class, user.getId());
        assertThat(storedAfterSetup).startsWith("enc:v1:");
        assertThat(storedAfterSetup).doesNotContain(secret);

        // Simulate a legacy unencrypted row written before V74 encryption rolled out.
        User legacyUser = createUser();
        String legacySecret = Totp.newSecret();
        jdbcTemplate.update("INSERT INTO user_two_factor (user_id, secret, enabled_at, last_used_step, created_at) "
                + "VALUES (?, ?, NOW(6), 0, NOW(6))", legacyUser.getId(), legacySecret);

        String challenge = login(legacyUser.getEmail()).path("challengeToken").asText();
        String code = Totp.code(legacySecret, Totp.stepAt(System.currentTimeMillis() / 1000));
        verify(challenge, code, false);

        String upgraded = jdbcTemplate.queryForObject(
                "SELECT secret FROM user_two_factor WHERE user_id = ?", String.class, legacyUser.getId());
        assertThat(upgraded).startsWith("enc:v1:");
        assertThat(upgraded).doesNotContain(legacySecret);
    }

    @Test
    void disableLocksOutAfterRepeatedWrongCodes() throws Exception {
        User user = createUser();
        String token = login(user.getEmail()).path("accessToken").asText();
        String secret = json(mockMvc.perform(post("/api/auth/2fa/setup")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("secret").asText();
        mockMvc.perform(post("/api/auth/2fa/enable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code",
                                Totp.code(secret, Totp.stepAt(System.currentTimeMillis() / 1000))))))
                .andExpect(status().isOk());

        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/auth/2fa/disable")
                            .header("Authorization", "Bearer " + token)
                            .header("X-Forwarded-For", "198.51.100." + (10 + i))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("code", "000000"))))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post("/api/auth/2fa/disable")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Forwarded-For", "198.51.100.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "000000"))))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(post("/api/auth/2fa/recovery-codes")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Forwarded-For", "198.51.100.100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "000000"))))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void statusNeedsASignedInUser() throws Exception {
        mockMvc.perform(get("/api/auth/2fa/status")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/2fa/setup")).andExpect(status().isUnauthorized());
    }

    private JsonNode login(String email) throws Exception {
        return json(mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("usernameOrEmail", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode login(String email, String trustedDevice) throws Exception {
        return json(mockMvc.perform(post("/api/auth/login")
                        .header("X-Omnia-Trusted-Device", trustedDevice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("usernameOrEmail", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode verify(String challengeToken, String code, boolean rememberDevice) throws Exception {
        return json(mockMvc.perform(post("/api/auth/2fa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "challengeToken", challengeToken, "code", code, "rememberDevice", rememberDevice))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode json(String body) throws Exception {
        return objectMapper.readTree(body);
    }

    private User createUser() {
        String unique = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return userRepository.save(User.builder()
                .firstName("Two")
                .lastName("Factor")
                .username("tf_" + unique)
                .email("tf_" + unique + "@example.com")
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .role(roleRepository.findByName("USER").orElseThrow())
                .emailVerified(true)
                .build());
    }
}
