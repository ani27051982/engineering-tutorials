package com.tutorials.java21.kem;

import java.io.PrintStream;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.DecapsulateException;
import javax.crypto.KEM;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Key Encapsulation Mechanism API (JEP 452, standard in Java 21): {@link KEM} lets a sender
 * derive a fresh shared secret key from the receiver's public key and send only a small
 * "encapsulation" that the receiver turns back into the same key with its private key.
 *
 * <p>KEMs are the building block of hybrid public-key encryption (HPKE, RFC 9180) and of the
 * post-quantum schemes (ML-KEM arrived in Java 24). Before Java 21 there was no standard API, so
 * every provider invented its own. The JDK ships {@code DHKEM} (RFC 9180) over X25519, X448 and
 * the NIST curves.
 *
 * <p>The flow:
 * <ol>
 *   <li>receiver: generate a key pair, publish the public key;</li>
 *   <li>sender: {@code kem.newEncapsulator(publicKey).encapsulate()} gives a {@link SecretKey}
 *       plus the encapsulation bytes; send the bytes;</li>
 *   <li>receiver: {@code kem.newDecapsulator(privateKey).decapsulate(bytes)} gives the same key.</li>
 * </ol>
 * The keys are random, so the demo prints only sizes and whether both sides agree.
 *
 * @author Animesh Kumar Dubey
 */
public final class KemExample {

    private KemExample() {
    }

    /**
     * Generates a fresh X25519 key pair for the receiver.
     *
     * @return the key pair
     * @throws GeneralSecurityException if X25519 is unavailable (it is built into every JDK 21)
     */
    public static KeyPair receiverKeys() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("X25519").generateKeyPair();
    }

    /**
     * Sender side: derives a shared key and the encapsulation to send.
     *
     * @param receiverPublic the receiver's public key
     * @return the encapsulated result (key for the sender, bytes for the wire)
     * @throws GeneralSecurityException if the key does not fit the algorithm
     */
    public static KEM.Encapsulated encapsulate(PublicKey receiverPublic) throws GeneralSecurityException {
        KEM kem = KEM.getInstance("DHKEM");
        // encapsulate() with no arguments returns the whole shared secret as a "Generic" key.
        return kem.newEncapsulator(receiverPublic).encapsulate();
    }

    /**
     * Receiver side: recovers the shared key from the encapsulation bytes.
     *
     * @param receiverPrivate the receiver's private key
     * @param encapsulation the bytes the sender transmitted
     * @return the shared secret key
     * @throws GeneralSecurityException if the bytes are malformed ({@link DecapsulateException})
     */
    public static SecretKey decapsulate(PrivateKey receiverPrivate, byte[] encapsulation)
            throws GeneralSecurityException {
        return KEM.getInstance("DHKEM").newDecapsulator(receiverPrivate).decapsulate(encapsulation);
    }

    /**
     * Full round trip that also uses the shared secret: the sender asks for a 16-byte AES key
     * (bytes 0..16 of the secret), encrypts a message with AES-GCM, and the receiver decrypts it.
     *
     * @param message the plaintext
     * @return the decrypted text, which equals {@code message}
     * @throws GeneralSecurityException on any crypto failure
     */
    public static String encryptAndDecrypt(String message) throws GeneralSecurityException {
        KeyPair receiver = receiverKeys();
        KEM kem = KEM.getInstance("DHKEM");
        // encapsulate(from, to, algorithm): take a slice of the shared secret as an "AES" key.
        KEM.Encapsulated sent = kem.newEncapsulator(receiver.getPublic()).encapsulate(0, 16, "AES");
        byte[] iv = new byte[12]; // fixed IV is fine ONLY because every key here is used once
        Cipher encrypt = Cipher.getInstance("AES/GCM/NoPadding");
        encrypt.init(Cipher.ENCRYPT_MODE, sent.key(), new GCMParameterSpec(128, iv));
        byte[] ciphertext = encrypt.doFinal(message.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        SecretKey receivedKey = kem.newDecapsulator(receiver.getPrivate())
                .decapsulate(sent.encapsulation(), 0, 16, "AES");
        Cipher decrypt = Cipher.getInstance("AES/GCM/NoPadding");
        decrypt.init(Cipher.DECRYPT_MODE, receivedKey, new GCMParameterSpec(128, iv));
        return new String(decrypt.doFinal(ciphertext), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Prints the walkthrough (sizes and agreement only; the key bytes are random).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Key Encapsulation Mechanism API (standard in Java 21, JEP 452) ==");
        try {
            KeyPair receiver = receiverKeys();
            KEM.Encapsulated sent = encapsulate(receiver.getPublic());
            SecretKey received = decapsulate(receiver.getPrivate(), sent.encapsulation());
            out.println("algorithm: DHKEM over X25519");
            out.println("encapsulation length = " + sent.encapsulation().length + " bytes");
            out.println("shared key length = " + sent.key().getEncoded().length + " bytes, algorithm "
                    + sent.key().getAlgorithm());
            out.println("both sides agree: " + Arrays.equals(sent.key().getEncoded(), received.getEncoded()));
            out.println("AES-GCM with the shared key: " + encryptAndDecrypt("hello KEM"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
