package com.ruoyi.aws.storage;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class AwsCredentialCipherTest {
    private static String key() {
        return Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    }

    @Test
    void authenticatesRandomizedVersionedEnvelopes() {
        String key = key();
        var cipher = new AwsCredentialCipher(key, new MockEnvironment());
        String secret = UUID.randomUUID().toString();
        String first = cipher.encrypt(secret);
        String second = cipher.encrypt(secret);
        assertThat(first).isNotEqualTo(second);
        assertThat(secret.equals(cipher.decrypt(first)) && secret.equals(cipher.decrypt(second))).isTrue();
        String[] fields = first.split("\\.");
        assertThat(fields).hasSize(4);
        for (int i = 0; i < fields.length; i++) {
            String[] tampered = fields.clone();
            tampered[i] = (fields[i].startsWith("A") ? "B" : "A") + fields[i].substring(1);
            assertThatThrownBy(() -> cipher.decrypt(String.join(".", tampered)))
                    .isInstanceOf(IllegalStateException.class).hasNoCause();
        }
        var other = new AwsCredentialCipher(key(), new MockEnvironment());
        assertThatThrownBy(() -> other.decrypt(first)).isInstanceOf(IllegalStateException.class).hasNoCause();
    }

    @Test
    void requiresStrictBase64KeyUnlessLocalIsTheOnlyExplicitProfile() {
        var env = new MockEnvironment();
        env.setDefaultProfiles("local");
        assertThatThrownBy(() -> new AwsCredentialCipher("", env)).isInstanceOf(IllegalStateException.class);
        env.setActiveProfiles("local", "prod");
        assertThatThrownBy(() -> new AwsCredentialCipher("", env)).isInstanceOf(IllegalStateException.class);
        env.setActiveProfiles("local");
        assertThatCode(() -> new AwsCredentialCipher("", env)).doesNotThrowAnyException();
        for (String invalid : new String[]{"%", Base64.getEncoder().encodeToString(new byte[31])}) {
            assertThatThrownBy(() -> new AwsCredentialCipher(invalid, env)).isInstanceOf(IllegalStateException.class)
                    .hasNoCause();
        }
    }
}
