package com.omnia.backend.security.twofactor;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TotpSecretCipherTest {

    private static final String VALID_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final String OTHER_KEY = Base64.getEncoder()
            .encodeToString("fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8));

    @Test
    void encryptsWithRandomIvAndDecryptsBack() {
        TotpSecretCipher cipher = new TotpSecretCipher(VALID_KEY);
        String secret = Totp.newSecret();

        String first = cipher.encrypt(secret);
        String second = cipher.encrypt(secret);

        assertThat(first).startsWith(TotpSecretCipher.PREFIX);
        assertThat(first).doesNotContain(secret);
        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.isEncrypted(first)).isTrue();
        assertThat(cipher.decrypt(first)).isEqualTo(secret);
        assertThat(cipher.decrypt(second)).isEqualTo(secret);
    }

    @Test
    void decryptPassesThroughLegacyPlaintextSecrets() {
        TotpSecretCipher cipher = new TotpSecretCipher(VALID_KEY);
        String legacy = Totp.newSecret();

        assertThat(cipher.isEncrypted(legacy)).isFalse();
        assertThat(cipher.isEncrypted(null)).isFalse();
        assertThat(cipher.decrypt(legacy)).isEqualTo(legacy);
    }

    @Test
    void rejectsInvalidKeysAndCorruptedCiphertext() {
        assertThatThrownBy(() -> new TotpSecretCipher(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TotpSecretCipher("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TotpSecretCipher("not-valid-base64!!!")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TotpSecretCipher(Base64.getEncoder().encodeToString("short".getBytes())))
                .isInstanceOf(IllegalArgumentException.class);

        TotpSecretCipher cipher = new TotpSecretCipher(VALID_KEY);
        TotpSecretCipher wrongKey = new TotpSecretCipher(OTHER_KEY);
        String encrypted = cipher.encrypt("JBSWY3DPEHPK3PXP");

        assertThatThrownBy(() -> cipher.encrypt(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.decrypt(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.decrypt(TotpSecretCipher.PREFIX + "AAAA")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> wrongKey.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
    }
}
