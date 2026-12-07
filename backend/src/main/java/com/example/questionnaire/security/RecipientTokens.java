package com.example.questionnaire.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Personal-link tokens: 128 random bits (see {@link ShareTokens}), stored only as a SHA-256 hash.
 * A database leak therefore does not give out working links; lookups go by hash. The raw token
 * exists in the email (or the downloaded link file) and nowhere else, and is never logged.
 */
public final class RecipientTokens {

    private RecipientTokens() {
    }

    public static String generate() {
        return ShareTokens.generate();
    }

    /** Lower-case hex SHA-256 (64 characters). */
    public static String hash(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean looksValid(String token) {
        return ShareTokens.looksValid(token);
    }
}
