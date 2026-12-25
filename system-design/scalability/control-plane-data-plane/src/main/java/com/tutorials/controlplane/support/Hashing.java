package com.tutorials.controlplane.support;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * SHA-256 and HMAC-SHA256 without checked exceptions.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    /**
     * A piece of cryptography that every JDK has.
     *
     * @param <T> its result
     */
    @FunctionalInterface
    public interface Crypto<T> {
        /**
         * Runs it.
         *
         * @return the result
         * @throws GeneralSecurityException if the JDK does not know the algorithm, or the key does not fit
         */
        T run() throws GeneralSecurityException;
    }

    private Hashing() {
    }

    /**
     * Runs a piece of cryptography that cannot fail unless the program is wrong.
     *
     * @param work the work
     * @param <T>  its result
     * @return the result
     */
    public static <T> T sure(Crypto<T> work) {
        try {
            return work.run();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * SHA-256 of a part of an array.
     *
     * @param bytes  the array
     * @param length how many bytes from its start
     * @return 32 bytes
     */
    public static byte[] sha256(byte[] bytes, int length) {
        MessageDigest digest = sure(() -> MessageDigest.getInstance("SHA-256"));
        digest.update(bytes, 0, length);
        return digest.digest();
    }

    /**
     * SHA-256 of a text, as hex.
     *
     * @param text the text
     * @return 64 characters
     */
    public static String sha256Hex(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(sha256(bytes, bytes.length));
    }

    /**
     * HMAC-SHA256 of a text.
     *
     * @param key  the shared key
     * @param text what to sign
     * @return 32 bytes
     */
    public static byte[] hmac(byte[] key, String text) {
        return sure(() -> {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        });
    }
}
