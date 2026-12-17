package integration.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.kdf.KeyDerivationExample;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KEM;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A realistic post-quantum hybrid-encryption flow built from two recent JDK features: the
 * ML-KEM key encapsulation mechanism (JEP 496, standard in Java 24) agrees on a shared secret, and the KDF
 * API (JEP 478, PREVIEW in Java 24) turns it into an AES-GCM key bound to a purpose string.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SecureMessagingIntegrationTest {

    /** What the sender transmits: the KEM ciphertext, the GCM nonce and the encrypted message. */
    private record Envelope(byte[] encapsulation, byte[] nonce, byte[] ciphertext) {
    }

    private static Envelope send(KeyPair recipient, String message) throws Exception {
        KEM.Encapsulated encapsulated = KEM.getInstance("ML-KEM").newEncapsulator(recipient.getPublic()).encapsulate();
        SecretKey aes = KeyDerivationExample.deriveAesKey(encapsulated.key().getEncoded(), "chat v1");
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, nonce));
        return new Envelope(encapsulated.encapsulation(), nonce, cipher.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }

    private static String receive(KeyPair recipient, Envelope envelope, String purpose) throws Exception {
        SecretKey shared = KEM.getInstance("ML-KEM").newDecapsulator(recipient.getPrivate()).decapsulate(envelope.encapsulation());
        SecretKey aes = KeyDerivationExample.deriveAesKey(shared.getEncoded(), purpose);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, aes, new GCMParameterSpec(128, envelope.nonce()));
        return new String(cipher.doFinal(envelope.ciphertext()), StandardCharsets.UTF_8);
    }

    @Test
    void recipientDecryptsWhatTheSenderEncrypted() throws Exception {
        KeyPair recipient = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
        Envelope envelope = send(recipient, "post-quantum hello");
        assertArrayEquals("post-quantum hello".getBytes(StandardCharsets.UTF_8),
                receive(recipient, envelope, "chat v1").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void keyBoundToAnotherPurposeCannotDecrypt() throws Exception {
        KeyPair recipient = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
        Envelope envelope = send(recipient, "secret");
        assertThrows(AEADBadTagException.class, () -> receive(recipient, envelope, "chat v2"));
    }

    @Test
    void anotherRecipientCannotDecrypt() throws Exception {
        KeyPair recipient = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
        KeyPair eavesdropper = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
        Envelope envelope = send(recipient, "secret");
        // ML-KEM uses implicit rejection: decapsulating with the wrong key yields a random-looking
        // secret instead of an error, so the failure shows up as a bad GCM tag.
        assertThrows(AEADBadTagException.class, () -> receive(eavesdropper, envelope, "chat v1"));
    }
}
