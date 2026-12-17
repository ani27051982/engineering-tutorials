package com.tutorials.java26.hpke;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import javax.crypto.Cipher;
import javax.crypto.spec.HPKEParameterSpec;

/**
 * Hybrid Public Key Encryption, HPKE (RFC 9180), as the new {@code Cipher} algorithm
 * {@code "HPKE"} in Java 26 (JDK-8325448, no JEP), configured with
 * {@link HPKEParameterSpec}.
 *
 * <p>The problem it solves: public-key algorithms cannot encrypt large data, so every protocol
 * combines a key agreement, a key derivation and a symmetric cipher, and getting that
 * combination right (nonces, context binding, key reuse) is where mistakes happen. HPKE is the
 * standard recipe, used by TLS Encrypted Client Hello, MLS group messaging and Oblivious HTTP:
 * <ol>
 *   <li>a KEM (here DHKEM with X25519) creates a fresh shared secret for the recipient's public
 *       key and an "encapsulation" (32 bytes for X25519) that only the recipient can open;</li>
 *   <li>a KDF (HKDF-SHA256) derives the symmetric key, bound to optional "info" context;</li>
 *   <li>an AEAD (AES-128-GCM) encrypts and authenticates the message (16-byte tag).</li>
 * </ol>
 * In Java it is an ordinary {@link Cipher}: the sender inits with the recipient's public key and
 * reads the encapsulation from {@code getIV()}; the recipient inits with its private key and
 * {@code spec.withEncapsulation(enc)}. Optional modes: {@code withPsk} (pre-shared key) and
 * {@code withAuthKey} (sender authentication).
 *
 * @author Animesh Kumar Dubey
 */
public final class HpkeExample {

    /** The cipher suite used throughout: X25519 + HKDF-SHA256 + AES-128-GCM. */
    public static final HPKEParameterSpec SUITE = HPKEParameterSpec.of(
            HPKEParameterSpec.KEM_DHKEM_X25519_HKDF_SHA256,
            HPKEParameterSpec.KDF_HKDF_SHA256,
            HPKEParameterSpec.AEAD_AES_128_GCM);

    private HpkeExample() {
    }

    /** What the sender transmits: the encapsulated key and the ciphertext. */
    public record Sealed(byte[] encapsulation, byte[] ciphertext) {
    }

    /**
     * Generates the recipient's X25519 key pair.
     *
     * @return a fresh key pair
     * @throws GeneralSecurityException if X25519 is unavailable
     */
    public static KeyPair recipientKeys() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("X25519").generateKeyPair();
    }

    /**
     * Encrypts a message for a recipient (single-shot HPKE, base mode).
     *
     * @param recipient the recipient's public key
     * @param info application context both sides must agree on (e.g. "chat v1")
     * @param message the plaintext
     * @return encapsulation plus ciphertext
     * @throws GeneralSecurityException on a crypto failure
     */
    public static Sealed seal(PublicKey recipient, byte[] info, byte[] message) throws GeneralSecurityException {
        Cipher sender = Cipher.getInstance("HPKE");
        sender.init(Cipher.ENCRYPT_MODE, recipient, SUITE.withInfo(info));
        byte[] encapsulation = sender.getIV(); // the KEM output the recipient needs
        return new Sealed(encapsulation, sender.doFinal(message));
    }

    /**
     * Decrypts a sealed message with the recipient's private key.
     *
     * @param recipient the recipient's private key
     * @param info the same context the sender used
     * @param sealed what the sender transmitted
     * @return the plaintext
     * @throws GeneralSecurityException if the key, info or ciphertext do not match (AEAD tag check)
     */
    public static byte[] open(PrivateKey recipient, byte[] info, Sealed sealed) throws GeneralSecurityException {
        Cipher receiver = Cipher.getInstance("HPKE");
        receiver.init(Cipher.DECRYPT_MODE, recipient, SUITE.withInfo(info).withEncapsulation(sealed.encapsulation()));
        return receiver.doFinal(sealed.ciphertext());
    }

    /**
     * Prints the walkthrough (sizes and outcomes only: keys and ciphertexts are random).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HPKE, hybrid public key encryption (RFC 9180, Java 26) ==");
        try {
            KeyPair keys = recipientKeys();
            byte[] info = "tutorial chat v1".getBytes(StandardCharsets.UTF_8);
            byte[] message = "meet at noon".getBytes(StandardCharsets.UTF_8);
            Sealed sealed = seal(keys.getPublic(), info, message);
            out.println("encapsulation: " + sealed.encapsulation().length + " bytes, ciphertext: "
                    + sealed.ciphertext().length + " bytes for a " + message.length + "-byte message (+16 tag)");
            out.println("recipient reads: " + new String(open(keys.getPrivate(), info, sealed), StandardCharsets.UTF_8));
            Sealed again = seal(keys.getPublic(), info, message);
            out.println("same message sealed twice gives different encapsulations: "
                    + !java.util.Arrays.equals(sealed.encapsulation(), again.encapsulation()));
            try {
                open(keys.getPrivate(), "other context".getBytes(StandardCharsets.UTF_8), sealed);
                out.println("wrong info: opened (unexpected)");
            } catch (GeneralSecurityException e) {
                out.println("wrong info: rejected (the AEAD tag check fails)");
            }
        } catch (GeneralSecurityException e) {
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
