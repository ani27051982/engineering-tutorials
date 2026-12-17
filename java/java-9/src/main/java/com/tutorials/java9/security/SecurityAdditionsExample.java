package com.tutorials.java9.security;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.DrbgParameters;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Developer-visible security additions in Java 9 (Standard):
 * <ul>
 *   <li>JEP 287: SHA-3 hash algorithms ({@code SHA3-224}, {@code SHA3-256}, {@code SHA3-384},
 *       {@code SHA3-512}).</li>
 *   <li>JEP 273: DRBG-based {@link SecureRandom} (NIST SP 800-90Ar1), configurable through
 *       {@link DrbgParameters}: strength, prediction resistance, reseeding.</li>
 *   <li>JEP 229: PKCS12 is the default keystore type ({@code KeyStore.getDefaultType()} was "jks").
 *       PKCS12 is a standard format other tools (OpenSSL) understand.</li>
 *   <li>JEP 219/244/249 (DTLS, TLS ALPN, OCSP stapling) are networking features: JVM / tooling, no code.</li>
 * </ul>
 * Random output is never printed; the demo prints algorithm names, parameters and fixed test vectors.
 *
 * @author Animesh Kumar Dubey
 */
public final class SecurityAdditionsExample {

    private SecurityAdditionsExample() {
    }

    /**
     * Hex digest of UTF-8 text.
     *
     * @param algorithm e.g. "SHA3-256"
     * @param text the input
     * @return lower-case hex
     * @throws NoSuchAlgorithmException if the algorithm is unknown
     */
    public static String hex(String algorithm, String text) throws NoSuchAlgorithmException {
        byte[] d = MessageDigest.getInstance(algorithm).digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    /**
     * A DRBG with explicit parameters: 256-bit strength, prediction resistance, a personalization string.
     *
     * @return the algorithm name and a description of the instantiation parameters
     * @throws NoSuchAlgorithmException if DRBG is unavailable
     */
    public static String drbg() throws NoSuchAlgorithmException {
        SecureRandom drbg = SecureRandom.getInstance("DRBG",
                DrbgParameters.instantiation(256, DrbgParameters.Capability.PR_AND_RESEED,
                        "tutorial".getBytes(StandardCharsets.UTF_8)));
        DrbgParameters.Instantiation p = (DrbgParameters.Instantiation) drbg.getParameters();
        byte[] sample = new byte[16];
        drbg.nextBytes(sample); // used, but never printed: it is random
        return "algorithm=" + drbg.getAlgorithm() + ", strength=" + p.getStrength() + ", capability=" + p.getCapability()
                + ", produced " + sample.length + " bytes";
    }

    /**
     * The default keystore type.
     *
     * @return "pkcs12" on Java 9+
     */
    public static String defaultKeystoreType() {
        return KeyStore.getDefaultType();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Security additions (JEPs 287, 273, 229; Standard in Java 9) ==");
        try {
            out.println("SHA3-256(\"abc\") = " + hex("SHA3-256", "abc"));
            out.println("SHA3-224(\"\")    = " + hex("SHA3-224", ""));
            out.println("DRBG: " + drbg());
        } catch (NoSuchAlgorithmException e) {
            out.println("unexpected: " + e);
        }
        out.println("KeyStore.getDefaultType() = " + defaultKeystoreType());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
