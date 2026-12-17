package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.kem.KemExample;
import java.security.InvalidKeyException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import javax.crypto.DecapsulateException;
import javax.crypto.KEM;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link KemExample}: agreement, independence of encapsulations, slicing a key
 * for AES and the error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KemExampleTest {

    /** Encapsulation and decapsulation produce the same shared secret on both sides. */
    @Test
    void senderAndReceiverDeriveTheSameKey() throws Exception {
        KeyPair receiver = KemExample.receiverKeys();
        KEM.Encapsulated sent = KemExample.encapsulate(receiver.getPublic());
        SecretKey received = KemExample.decapsulate(receiver.getPrivate(), sent.encapsulation());
        assertArrayEquals(sent.key().getEncoded(), received.getEncoded());
        assertEquals(32, sent.encapsulation().length);
    }

    /** Every encapsulation uses fresh randomness, so two keys for the same receiver differ. */
    @Test
    void eachEncapsulationProducesAFreshKey() throws Exception {
        KeyPair receiver = KemExample.receiverKeys();
        byte[] first = KemExample.encapsulate(receiver.getPublic()).key().getEncoded();
        byte[] second = KemExample.encapsulate(receiver.getPublic()).key().getEncoded();
        assertFalse(Arrays.equals(first, second));
    }

    /** The shared secret works as an AES key end to end. */
    @Test
    void sharedSecretEncryptsAndDecrypts() throws Exception {
        assertEquals("secret message", KemExample.encryptAndDecrypt("secret message"));
    }

    /** Error path: a truncated encapsulation is rejected with DecapsulateException. */
    @Test
    void wrongLengthEncapsulationIsRejected() throws Exception {
        KeyPair receiver = KemExample.receiverKeys();
        assertThrows(DecapsulateException.class, () -> KemExample.decapsulate(receiver.getPrivate(), new byte[5]));
    }

    /** Error path: an RSA key cannot be used with the X25519-based DHKEM. */
    @Test
    void keyOfAnotherAlgorithmIsRejected() throws Exception {
        KeyPair rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        assertThrows(InvalidKeyException.class, () -> KemExample.encapsulate(rsa.getPublic()));
    }
}
