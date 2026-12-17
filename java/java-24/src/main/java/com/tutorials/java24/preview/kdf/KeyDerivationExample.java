package com.tutorials.java24.preview.kdf;

import java.io.PrintStream;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.KDF;
import javax.crypto.SecretKey;
import javax.crypto.spec.HKDFParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Key Derivation Function API (JEP 478, PREVIEW in Java 24, first preview; standard in Java 25 as
 * JEP 510, with the same API):
 * {@link KDF} turns input keying material into one or more strong keys. The JDK ships HKDF
 * (RFC 5869) as "HKDF-SHA256", "HKDF-SHA384" and "HKDF-SHA512".
 *
 * <p>The problem it solves: before Java 24 there was no standard KDF API, so code either misused
 * {@code Mac} to hand-roll HKDF or pulled in a crypto library. HKDF is needed everywhere: TLS 1.3,
 * HPKE, Signal, and the post-quantum KEMs (a shared secret is passed through a KDF before use).
 *
 * <p>HKDF has two steps, and the API mirrors them:
 * <ol>
 *   <li><b>extract</b>: mix input keying material (IKM) and an optional salt into a fixed-size
 *       pseudo-random key (PRK);</li>
 *   <li><b>expand</b>: stretch the PRK into L bytes of output keying material (OKM), bound to a
 *       context string "info".</li>
 * </ol>
 * {@link HKDFParameterSpec#ofExtract()} builds extract-only, extract-then-expand, and
 * {@link HKDFParameterSpec#expandOnly} builds expand-only parameters.
 *
 * <p>The demo uses RFC 5869 test case 1, so its output is the published, fixed answer.
 * Requires {@code --enable-preview} on JDK 24. [PREVIEW in Java 24, JEP 478]
 *
 * @author Animesh Kumar Dubey
 */
public final class KeyDerivationExample {

    private static final HexFormat HEX = HexFormat.of();

    /** RFC 5869 test case 1 input keying material: 22 bytes of 0x0b. */
    public static final byte[] RFC5869_IKM = HEX.parseHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
    /** RFC 5869 test case 1 salt. */
    public static final byte[] RFC5869_SALT = HEX.parseHex("000102030405060708090a0b0c");
    /** RFC 5869 test case 1 info. */
    public static final byte[] RFC5869_INFO = HEX.parseHex("f0f1f2f3f4f5f6f7f8f9");
    /** RFC 5869 test case 1 expected OKM (42 bytes). */
    public static final String RFC5869_OKM =
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865";
    /** RFC 5869 test case 1 expected PRK (32 bytes). */
    public static final String RFC5869_PRK = "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5";

    private KeyDerivationExample() {
    }

    /**
     * Extract-then-expand in one call, returning raw bytes.
     *
     * @param ikm input keying material
     * @param salt salt (may be empty)
     * @param info context string
     * @param length number of output bytes
     * @return the derived bytes
     * @throws InvalidAlgorithmParameterException if e.g. the length is too large for HKDF
     * @throws NoSuchAlgorithmException if HKDF-SHA256 is missing (never on a standard JDK)
     */
    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length)
            throws InvalidAlgorithmParameterException, NoSuchAlgorithmException {
        KDF hkdf = KDF.getInstance("HKDF-SHA256");
        HKDFParameterSpec params = HKDFParameterSpec.ofExtract()
                .addIKM(ikm)
                .addSalt(salt)
                .thenExpand(info, length);
        return hkdf.deriveData(params);
    }

    /**
     * Derives an AES key directly (deriveKey instead of deriveData): the result is a
     * {@link SecretKey} with algorithm "AES", ready for a {@code Cipher}.
     *
     * @param sharedSecret e.g. the output of a key agreement or a KEM
     * @param purpose context, so different purposes get unrelated keys
     * @return a 256-bit AES key
     * @throws InvalidAlgorithmParameterException if the parameters are rejected
     * @throws NoSuchAlgorithmException if HKDF-SHA256 or AES is missing
     */
    public static SecretKey deriveAesKey(byte[] sharedSecret, String purpose)
            throws InvalidAlgorithmParameterException, NoSuchAlgorithmException {
        KDF hkdf = KDF.getInstance("HKDF-SHA256");
        return hkdf.deriveKey("AES", HKDFParameterSpec.ofExtract()
                .addIKM(sharedSecret)
                .thenExpand(purpose.getBytes(java.nio.charset.StandardCharsets.UTF_8), 32));
    }

    /**
     * The two steps separately: extract-only gives the PRK, expand-only stretches it. The result
     * equals the one-call version, which shows what the one-call version does internally.
     *
     * @param ikm input keying material
     * @param salt salt
     * @param info context
     * @param length output length
     * @return the derived bytes
     * @throws InvalidAlgorithmParameterException if the parameters are rejected
     * @throws NoSuchAlgorithmException if HKDF-SHA256 is missing
     */
    public static byte[] extractThenExpandSeparately(byte[] ikm, byte[] salt, byte[] info, int length)
            throws InvalidAlgorithmParameterException, NoSuchAlgorithmException {
        KDF hkdf = KDF.getInstance("HKDF-SHA256");
        // Step 1: the PRK. Keep it as a SecretKey so it never needs to be exposed as bytes.
        SecretKey prk = hkdf.deriveKey("Generic", HKDFParameterSpec.ofExtract().addIKM(ikm).addSalt(salt).extractOnly());
        // Step 2: expand the PRK.
        return hkdf.deriveData(HKDFParameterSpec.expandOnly(prk, info, length));
    }

    /**
     * The pseudo-random key from the extract step alone.
     *
     * @param ikm input keying material
     * @param salt salt
     * @return the 32-byte PRK
     * @throws InvalidAlgorithmParameterException if the parameters are rejected
     * @throws NoSuchAlgorithmException if HKDF-SHA256 is missing
     */
    public static byte[] extractOnly(byte[] ikm, byte[] salt)
            throws InvalidAlgorithmParameterException, NoSuchAlgorithmException {
        return KDF.getInstance("HKDF-SHA256").deriveData(HKDFParameterSpec.ofExtract().addIKM(ikm).addSalt(salt).extractOnly());
    }

    /**
     * Wraps raw bytes as a key, e.g. to use a derived PRK with {@code expandOnly}.
     *
     * @param bytes key bytes
     * @return a generic secret key
     */
    public static SecretKey asKey(byte[] bytes) {
        return new SecretKeySpec(bytes, "Generic");
    }

    /**
     * Prints the walkthrough with RFC 5869 test case 1.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Key Derivation Function API [PREVIEW in Java 24, JEP 478] ==");
        try {
            byte[] okm = hkdfSha256(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 42);
            out.println("HKDF-SHA256 RFC 5869 case 1 OKM = " + HEX.formatHex(okm));
            out.println("matches the RFC: " + HEX.formatHex(okm).equals(RFC5869_OKM));
            out.println("extract-only PRK                = " + HEX.formatHex(extractOnly(RFC5869_IKM, RFC5869_SALT)));
            out.println("extract + expand separately equal: "
                    + HEX.formatHex(extractThenExpandSeparately(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 42)).equals(RFC5869_OKM));
            SecretKey aes = deriveAesKey(RFC5869_IKM, "file-encryption");
            out.println("deriveKey(\"AES\") -> algorithm " + aes.getAlgorithm() + ", " + aes.getEncoded().length * 8 + " bits");
            try {
                hkdfSha256(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 255 * 32 + 1);
            } catch (InvalidAlgorithmParameterException | IllegalArgumentException e) {
                out.println("length 255*32+1 rejected: " + e.getClass().getSimpleName());
            }
        } catch (InvalidAlgorithmParameterException | NoSuchAlgorithmException e) {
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
