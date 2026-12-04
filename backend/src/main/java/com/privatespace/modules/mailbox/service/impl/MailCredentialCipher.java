package com.privatespace.modules.mailbox.service.impl;

import com.privatespace.common.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/** Server-side AES-GCM credential storage, using a mailbox-specific deployment secret. */
@Component
final class MailCredentialCipher {
    private static final byte FORMAT_VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;

    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    MailCredentialCipher(@Value("${PRIVATE_SPACE_MAIL_ENCRYPTION_KEY:}") String configuredKey) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(configuredKey.strip());
        } catch (IllegalArgumentException ignored) {
            decoded = new byte[0];
        }
        key = decoded.length == 32 ? new SecretKeySpec(decoded, "AES") : null;
        Arrays.fill(decoded, (byte) 0);
    }

    boolean ready() {
        return key != null;
    }

    byte[] encrypt(long owner, String id, String provider, String address, String secret) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] plaintext = secret.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] ciphertext = cipher(Cipher.ENCRYPT_MODE, nonce, owner, id, provider, address).doFinal(plaintext);
            return ByteBuffer.allocate(1 + NONCE_BYTES + ciphertext.length)
                    .put(FORMAT_VERSION).put(nonce).put(ciphertext).array();
        } catch (GeneralSecurityException ignored) {
            throw unavailable();
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    String decrypt(long owner, String id, String provider, String address, byte[] payload) {
        if (payload == null || payload.length < 1 + NONCE_BYTES + TAG_BYTES || payload[0] != FORMAT_VERSION) {
            throw unavailable();
        }
        byte[] nonce = Arrays.copyOfRange(payload, 1, 1 + NONCE_BYTES);
        try {
            byte[] plaintext = cipher(Cipher.DECRYPT_MODE, nonce, owner, id, provider, address)
                    .doFinal(payload, 1 + NONCE_BYTES, payload.length - 1 - NONCE_BYTES);
            try {
                return new String(plaintext, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        } catch (GeneralSecurityException ignored) {
            throw unavailable();
        }
    }

    private Cipher cipher(int mode, byte[] nonce, long owner, String id, String provider, String address)
            throws GeneralSecurityException {
        if (!ready()) throw unavailable();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, nonce));
        String context = "workbench:mail:" + owner + ":" + id + ":" + provider + ":" + address + ":imap:v1";
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    static ApiException unavailable() {
        return new ApiException(503, "MAIL_KEY_UNAVAILABLE", "邮箱凭据加密密钥不可用，请检查工作台后端配置。");
    }
}
