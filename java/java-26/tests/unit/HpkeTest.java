package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java26.hpke.HpkeExample;
import com.tutorials.java26.hpke.HpkeExample.Sealed;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HpkeExample}: the new {@code "HPKE"} cipher (RFC 9180) with
 * X25519 / HKDF-SHA256 / AES-128-GCM.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HpkeTest {

    private static final byte[] INFO = "test v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MESSAGE = "attack at dawn".getBytes(StandardCharsets.UTF_8);
    private static KeyPair keys;

    @BeforeAll
    static void generateKeys() throws GeneralSecurityException {
        keys = HpkeExample.recipientKeys();
    }

    @Test
    void roundTrip() throws GeneralSecurityException {
        Sealed sealed = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        assertArrayEquals(MESSAGE, HpkeExample.open(keys.getPrivate(), INFO, sealed));
    }

    @Test
    void sizesFollowTheSuite() throws GeneralSecurityException {
        Sealed sealed = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        assertEquals(32, sealed.encapsulation().length);              // an X25519 public value
        assertEquals(MESSAGE.length + 16, sealed.ciphertext().length); // AES-GCM adds a 16-byte tag
    }

    @Test
    void everySealUsesAFreshEncapsulation() throws GeneralSecurityException {
        Sealed a = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        Sealed b = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        assertFalse(Arrays.equals(a.encapsulation(), b.encapsulation()));
        assertFalse(Arrays.equals(a.ciphertext(), b.ciphertext()));
    }

    @Test
    void differentInfoIsRejected() throws GeneralSecurityException {
        Sealed sealed = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        assertThrows(GeneralSecurityException.class,
                () -> HpkeExample.open(keys.getPrivate(), "other".getBytes(StandardCharsets.UTF_8), sealed));
    }

    @Test
    void anotherRecipientCannotOpen() throws GeneralSecurityException {
        Sealed sealed = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        KeyPair stranger = HpkeExample.recipientKeys();
        assertThrows(GeneralSecurityException.class, () -> HpkeExample.open(stranger.getPrivate(), INFO, sealed));
    }

    @Test
    void tamperedCiphertextIsRejected() throws GeneralSecurityException {
        Sealed sealed = HpkeExample.seal(keys.getPublic(), INFO, MESSAGE);
        byte[] tampered = sealed.ciphertext().clone();
        tampered[0] ^= 1;
        assertThrows(GeneralSecurityException.class,
                () -> HpkeExample.open(keys.getPrivate(), INFO, new Sealed(sealed.encapsulation(), tampered)));
    }
}
