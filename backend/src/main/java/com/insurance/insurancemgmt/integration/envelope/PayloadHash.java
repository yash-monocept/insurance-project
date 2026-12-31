package com.insurance.insurancemgmt.integration.envelope;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * SHA-256 helpers for the raw bytes of an integration message.
 *
 * <p>Signing (ADR-0003) and idempotency request hashing (ADR-0006) both need
 * the lowercase hex SHA-256 of the exact wire payload; keeping one
 * implementation guarantees the two layers agree on the encoding.</p>
 */
public final class PayloadHash {

    private PayloadHash() {
    }

    /**
     * Returns the lowercase hex SHA-256 digest of {@code rawBytes}.
     */
    public static String sha256Hex(byte[] rawBytes) {
        Objects.requireNonNull(rawBytes, "rawBytes");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawBytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /**
     * Returns the lowercase hex SHA-256 digest of the UTF-8 bytes of
     * {@code text}.
     */
    public static String sha256Hex(String text) {
        Objects.requireNonNull(text, "text");
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }
}
