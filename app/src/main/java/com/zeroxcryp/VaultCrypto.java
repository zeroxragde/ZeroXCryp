package com.zeroxcryp;

import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM encryption compatible byte-for-byte with WebCrypto in web/app.js.
 * - vault_key_b64: 32 raw bytes encoded as URL-safe Base64 without padding.
 * - nonce: 12 random bytes encoded as standard Base64 (with padding, no wrap).
 * - ciphertext: AES-256-GCM ciphertext with 16-byte (128-bit) auth tag appended,
 *   encoded as standard Base64 (with padding, no wrap).
 */
public final class VaultCrypto {
    private static final String CIPHER_ALGORITHM = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private VaultCrypto() {
    }

    public static final class EncryptedData {
        public final String nonceB64;
        public final String ciphertextB64;

        public EncryptedData(String nonceB64, String ciphertextB64) {
            this.nonceB64 = nonceB64;
            this.ciphertextB64 = ciphertextB64;
        }
    }

    public static SecretKey importKey(String vaultKeyB64) {
        if (vaultKeyB64 == null) {
            throw new IllegalArgumentException("Falta la clave de cifrado.");
        }
        String trimmed = vaultKeyB64.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Falta la clave de cifrado.");
        }
        byte[] raw = Base64.decode(trimmed, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        if (raw.length != KEY_BYTES) {
            throw new IllegalArgumentException("Clave de cifrado inválida.");
        }
        SecretKeySpec spec = new SecretKeySpec(raw, "AES");
        // Clear intermediate copy
        for (int i = 0; i < raw.length; i++) {
            raw[i] = 0;
        }
        return spec;
    }

    public static EncryptedData encrypt(SecretKey key, JSONObject payload)
        throws GeneralSecurityException {
        if (key == null) {
            throw new IllegalStateException("La bóveda no está desbloqueada.");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(nonce);

        byte[] plainBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        byte[] encrypted = cipher.doFinal(plainBytes);

        // Zero plaintext buffer
        for (int i = 0; i < plainBytes.length; i++) {
            plainBytes[i] = 0;
        }

        String nonceB64 = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String ciphertextB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP);
        return new EncryptedData(nonceB64, ciphertextB64);
    }

    public static JSONObject decrypt(SecretKey key, String nonceB64, String ciphertextB64)
        throws GeneralSecurityException, JSONException {
        if (key == null) {
            throw new IllegalStateException("La bóveda no está desbloqueada.");
        }
        if (nonceB64 == null || ciphertextB64 == null) {
            throw new GeneralSecurityException("Datos cifrados incompletos.");
        }
        byte[] nonce = Base64.decode(nonceB64.trim(), Base64.DEFAULT);
        byte[] ciphertext = Base64.decode(ciphertextB64.trim(), Base64.DEFAULT);

        Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        byte[] plainBytes = cipher.doFinal(ciphertext);
        try {
            return new JSONObject(new String(plainBytes, StandardCharsets.UTF_8));
        } finally {
            for (int i = 0; i < plainBytes.length; i++) {
                plainBytes[i] = 0;
            }
        }
    }

    public static String newItemId() {
        return UUID.randomUUID().toString();
    }
}
