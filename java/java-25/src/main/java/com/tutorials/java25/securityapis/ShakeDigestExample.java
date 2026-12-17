package com.tutorials.java25.securityapis;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHAKE extendable-output functions as {@link MessageDigest} algorithms (Java 25 security
 * addition, no JEP): "SHAKE128-256" (SHAKE128 with 256 bits of output) and "SHAKE256-512"
 * (SHAKE256 with 512 bits). SHAKE is part of SHA-3 (FIPS 202) and is used inside the
 * post-quantum algorithms ML-KEM and ML-DSA (added in Java 24).
 *
 * <p>The problem: SHAKE was implemented inside the JDK but not reachable through the standard
 * API, so code needed a third-party provider for it.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShakeDigestExample {

    private static final HexFormat HEX = HexFormat.of();

    private ShakeDigestExample() {
    }

    /**
     * Hashes UTF-8 text with the named digest.
     *
     * @param algorithm e.g. "SHAKE128-256"
     * @param text input
     * @return the digest as lower-case hex
     * @throws NoSuchAlgorithmException if the JDK does not offer the algorithm
     */
    public static String hex(String algorithm, String text) throws NoSuchAlgorithmException {
        return HEX.formatHex(MessageDigest.getInstance(algorithm).digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Output size in bytes of a digest algorithm.
     *
     * @param algorithm the name
     * @return digest length in bytes
     * @throws NoSuchAlgorithmException if unknown
     */
    public static int length(String algorithm) throws NoSuchAlgorithmException {
        return MessageDigest.getInstance(algorithm).getDigestLength();
    }

    /**
     * Prints the walkthrough: digests of "abc" are fixed by the standard.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== SHAKE128-256 and SHAKE256-512 message digests (Java 25) ==");
        try {
            out.println("SHAKE128-256(\"abc\") = " + hex("SHAKE128-256", "abc"));
            out.println("SHAKE256-512(\"abc\") = " + hex("SHAKE256-512", "abc"));
            out.println("digest lengths: " + length("SHAKE128-256") + " and " + length("SHAKE256-512") + " bytes");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
