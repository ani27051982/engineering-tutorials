package com.tutorials.java11.security;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;

/**
 * Security additions in Java 11, all usable through the existing JCA/JSSE APIs:
 *
 * <ul>
 *   <li><b>JEP 324, Curve25519 and Curve448 key agreement</b>: {@code KeyPairGenerator} and
 *       {@code KeyAgreement} with the algorithm names {@code "X25519"} and {@code "X448"}. These
 *       curves are fast and designed to be hard to implement wrongly (no special cases that leak
 *       timing), and TLS 1.3 lists both for its key exchange.</li>
 *   <li><b>JEP 329, ChaCha20 and Poly1305</b>: the {@code "ChaCha20-Poly1305"} cipher, an
 *       authenticated (AEAD) stream cipher that is fast in software, a good alternative to
 *       AES-GCM on CPUs without AES instructions. It takes a 256-bit key and a 96-bit nonce that
 *       must never be reused with the same key.</li>
 *   <li><b>JEP 332, TLS 1.3</b>: the JSSE provider supports {@code "TLSv1.3"} and enables it by
 *       default; nothing changes in code that already uses {@code SSLContext}/{@code HttpClient}.</li>
 * </ul>
 *
 * <p>Status: Standard (JEP 324, 329, 332).
 *
 * @author Animesh Kumar Dubey
 */
public final class ModernCryptoExample {

    private ModernCryptoExample() {
    }

    /**
     * Elliptic-curve Diffie-Hellman with X25519 or X448: two parties each make a key pair, swap
     * public keys, and compute the same shared secret without ever sending it.
     *
     * @param curve "X25519" (32-byte secret) or "X448" (56-byte secret)
     * @return {@code [aliceSecret, bobSecret]}: equal arrays when the exchange worked
     * @throws GeneralSecurityException if the curve name is unknown
     */
    public static byte[][] keyAgreement(String curve) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(curve);
        KeyPair alice = generator.generateKeyPair();
        KeyPair bob = generator.generateKeyPair();

        // Each side combines its own PRIVATE key with the other side's PUBLIC key.
        KeyAgreement aliceSide = KeyAgreement.getInstance(curve);
        aliceSide.init(alice.getPrivate());
        aliceSide.doPhase(bob.getPublic(), true);

        KeyAgreement bobSide = KeyAgreement.getInstance(curve);
        bobSide.init(bob.getPrivate());
        bobSide.doPhase(alice.getPublic(), true);

        return new byte[][] {aliceSide.generateSecret(), bobSide.generateSecret()};
    }

    /** A fixed 256-bit demo key (real code: {@code KeyGenerator.getInstance("ChaCha20")}). */
    public static SecretKey demoKey() {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        return new SecretKeySpec(bytes, "ChaCha20");
    }

    /**
     * Encrypts with ChaCha20-Poly1305. The result is ciphertext followed by a 16-byte tag.
     *
     * @param nonce 12 bytes, unique per message for a given key
     * @throws GeneralSecurityException on a bad key or nonce
     */
    public static byte[] encrypt(SecretKey key, byte[] nonce, byte[] plaintext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
        // ChaCha20-Poly1305 takes its nonce through an IvParameterSpec.
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(nonce));
        return cipher.doFinal(plaintext);
    }

    /**
     * Decrypts and verifies; any change to the ciphertext makes the tag check fail with
     * {@code AEADBadTagException}.
     *
     * @throws GeneralSecurityException on a bad key, nonce or a tampered message
     */
    public static byte[] decrypt(SecretKey key, byte[] nonce, byte[] sealed) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
        cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(nonce));
        return cipher.doFinal(sealed);
    }

    /** True when the default JSSE provider offers TLS 1.3. */
    public static boolean supportsTls13() throws NoSuchAlgorithmException {
        List<String> protocols = Arrays.asList(SSLContext.getDefault().getSupportedSSLParameters().getProtocols());
        return protocols.contains("TLSv1.3");
    }

    /** Lower-case hex, for printing bytes. */
    public static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte b : bytes) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }

    /** Prints the walkthrough; only deterministic facts are printed (never the random keys). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 324/329/332] X25519/X448, ChaCha20-Poly1305, TLS 1.3");
        try {
            for (String curve : List.of("X25519", "X448")) {
                byte[][] secrets = keyAgreement(curve);
                out.println(curve + ": both sides computed the same secret = " + Arrays.equals(secrets[0], secrets[1])
                        + " (" + secrets[0].length + " bytes)");
            }
            SecretKey key = demoKey();
            byte[] nonce = new byte[12]; // all zero: fine for ONE demo message, never reuse in real code
            byte[] sealed = encrypt(key, nonce, "attack at dawn".getBytes(StandardCharsets.UTF_8));
            out.println("ChaCha20-Poly1305 sealed (" + sealed.length + " bytes = 14 + 16-byte tag): " + hex(sealed));
            out.println("decrypted: " + new String(decrypt(key, nonce, sealed), StandardCharsets.UTF_8));
            sealed[0] ^= 1; // flip one bit
            try {
                decrypt(key, nonce, sealed);
                out.println("tampered message accepted?!");
            } catch (GeneralSecurityException e) {
                out.println("tampered message rejected: " + e.getClass().getSimpleName());
            }
            out.println("TLSv1.3 supported by SSLContext.getDefault(): " + supportsTls13());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
