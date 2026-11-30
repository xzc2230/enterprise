package com.ruoyi.aws.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

@Component
public final class AwsCredentialCipher {
    private static final String VERSION = "AQ==";
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public AwsCredentialCipher(@Value("${aws.storage.master-key:}") String encoded, Environment env) {
        byte[] bytes;
        if (encoded.isEmpty() && Arrays.equals(env.getActiveProfiles(), new String[]{"local"})) {
            bytes = random.generateSeed(32);
        } else {
            try {
                bytes = Base64.getDecoder().decode(encoded);
            } catch (IllegalArgumentException invalid) {
                throw invalidKey();
            }
        }
        try {
            if (bytes.length != 32) throw invalidKey();
            key = new SecretKeySpec(bytes, "AES");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public String encrypt(String value) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] clear = value.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv).doFinal(clear);
            int tag = sealed.length - TAG_BYTES;
            var encoder = Base64.getEncoder();
            return String.join(".", VERSION, encoder.encodeToString(iv),
                    encoder.encodeToString(Arrays.copyOf(sealed, tag)),
                    encoder.encodeToString(Arrays.copyOfRange(sealed, tag, sealed.length)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Credential encryption failed");
        } finally {
            Arrays.fill(clear, (byte) 0);
        }
    }

    public String verificationProof(String... fields) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
            byte[] derived = mac.doFinal("file-center/probe-proof/v1".getBytes(StandardCharsets.US_ASCII));
            mac.init(new SecretKeySpec(derived, "HmacSHA256"));
            Arrays.fill(derived, (byte) 0);
            for (String field : fields) {
                byte[] data = field.getBytes(StandardCharsets.UTF_8);
                mac.update(java.nio.ByteBuffer.allocate(4).putInt(data.length).array());
                mac.update(data);
                Arrays.fill(data, (byte) 0);
            }
            return Base64.getEncoder().encodeToString(mac.doFinal());
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Verification proof unavailable");
        }
    }

    public String decrypt(String envelope) {
        try {
            String[] parts = envelope.split("\\.", -1);
            if (parts.length != 4 || !VERSION.equals(parts[0])) throw invalidEnvelope();
            byte[] iv = decode(parts[1]);
            byte[] data = decode(parts[2]);
            byte[] tag = decode(parts[3]);
            if (iv.length != IV_BYTES || tag.length != TAG_BYTES) throw invalidEnvelope();
            byte[] sealed = Arrays.copyOf(data, data.length + tag.length);
            System.arraycopy(tag, 0, sealed, data.length, tag.length);
            byte[] clear = cipher(Cipher.DECRYPT_MODE, iv).doFinal(sealed);
            try {
                return new String(clear, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(clear, (byte) 0);
            }
        } catch (NullPointerException | IllegalArgumentException | GeneralSecurityException failure) {
            throw invalidEnvelope();
        }
    }

    private byte[] decode(String field) {
        byte[] bytes = Base64.getDecoder().decode(field);
        if (!Base64.getEncoder().encodeToString(bytes).equals(field)) throw invalidEnvelope();
        return bytes;
    }

    private Cipher cipher(int mode, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, iv));
        cipher.updateAAD(VERSION.getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }

    private static IllegalStateException invalidKey() {
        return new IllegalStateException("Configure AWS_STORAGE_MASTER_KEY with a Base64-encoded 32-byte key");
    }

    private static IllegalStateException invalidEnvelope() {
        return new IllegalStateException("Stored credentials could not be authenticated");
    }
}
