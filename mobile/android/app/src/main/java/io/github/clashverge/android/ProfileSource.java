package io.github.clashverge.android;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class ProfileSource {
    private ProfileSource() {}

    static String encode(String normalized, String original) {
        return digest(normalized) + "\n" + original;
    }

    static String restore(String normalized, String stored) {
        if (stored == null || stored.length() < 65 || stored.charAt(64) != '\n'
                || !stored.substring(0, 64).equals(digest(normalized))) return normalized;
        return stored.substring(65);
    }

    private static String digest(String content) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte value : bytes) result.append(Character.forDigit((value >> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
            return result.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
