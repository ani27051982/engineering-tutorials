package com.tutorials.java8.security;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A few developer-visible security additions in Java 8 (Standard):
 * <ul>
 *   <li>JEP 130: SHA-224 message digests ({@code MessageDigest.getInstance("SHA-224")}).</li>
 *   <li>JEP 121: stronger password-based key derivation, e.g. {@code PBKDF2WithHmacSHA256}.</li>
 *   <li>JEP 123: {@link SecureRandom#getInstanceStrong()} returns the platform's strongest
 *       generator, configured by the {@code securerandom.strongAlgorithms} security property.
 *       It may block while gathering entropy, so this lesson only looks it up and never asks it
 *       for bytes.</li>
 *   <li>JEP 115: AEAD cipher suites; the {@code AES/GCM/NoPadding} cipher is available.</li>
 * </ul>
 * All outputs below come from fixed inputs, so they are deterministic test vectors.
 *
 * @author Animesh Kumar Dubey
 */
public final class SecurityAdditionsExample {

    private SecurityAdditionsExample() {
    }

    /**
     * SHA-224 of UTF-8 text as lower-case hex.
     *
     * @param text the input
     * @return the 56-hex-digit digest
     * @throws NoSuchAlgorithmException never on Java 8+
     */
    public static String sha224Hex(String text) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-224").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    /**
     * Derives a key from a password with PBKDF2-HMAC-SHA256 and returns its first bytes as hex.
     *
     * @param password the password
     * @param salt the salt (fixed here so the result is reproducible; random in real code)
     * @param iterations iteration count (use 100000+ in real code)
     * @return the first 8 bytes of the derived 256-bit key, hex
     * @throws GeneralSecurityException if the algorithm is missing
     */
    public static String pbkdf2Prefix(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        KeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        SecretKey key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec);
        byte[] bytes = key.getEncoded();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            sb.append(String.format("%02x", bytes[i] & 0xff));
        }
        return sb.toString();
    }

    /**
     * Whether a strong SecureRandom can be obtained (it is not used, because it may block).
     *
     * @return true when getInstanceStrong succeeded
     */
    public static boolean strongRandomAvailable() {
        try {
            return SecureRandom.getInstanceStrong() != null;
        } catch (NoSuchAlgorithmException e) {
            return false;
        }
    }

    /**
     * Round-trips text through AES/GCM with a fixed key and IV (never reuse an IV in real code).
     *
     * @param text the plaintext
     * @return the decrypted text, which must equal the input
     * @throws GeneralSecurityException if encryption fails
     */
    public static String gcmRoundTrip(String text) throws GeneralSecurityException {
        SecretKeySpec key = new SecretKeySpec(new byte[16], "AES");
        javax.crypto.spec.GCMParameterSpec iv = new javax.crypto.spec.GCMParameterSpec(128, new byte[12]);
        Cipher enc = Cipher.getInstance("AES/GCM/NoPadding");
        enc.init(Cipher.ENCRYPT_MODE, key, iv);
        byte[] cipherText = enc.doFinal(text.getBytes(StandardCharsets.UTF_8));
        Cipher dec = Cipher.getInstance("AES/GCM/NoPadding");
        dec.init(Cipher.DECRYPT_MODE, key, iv);
        return new String(dec.doFinal(cipherText), StandardCharsets.UTF_8);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Security additions (JEPs 115, 121, 123, 130; Standard in Java 8) ==");
        try {
            out.println("SHA-224(\"abc\") = " + sha224Hex("abc"));
            out.println("PBKDF2WithHmacSHA256(\"secret\", salt, 1000) first 8 bytes = "
                    + pbkdf2Prefix("secret".toCharArray(), "salt-1234".getBytes(StandardCharsets.UTF_8), 1000));
            out.println("AES/GCM round trip: " + gcmRoundTrip("attack at dawn"));
        } catch (GeneralSecurityException e) {
            out.println("unexpected: " + e);
        }
        out.println("SecureRandom.getInstanceStrong() available: " + strongRandomAvailable());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
