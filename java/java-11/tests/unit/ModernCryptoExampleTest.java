package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.security.ModernCryptoExample;
import java.nio.charset.StandardCharsets;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ModernCryptoExample}: key agreement, AEAD round trip and tamper checks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModernCryptoExampleTest {

    private final SecretKey key = ModernCryptoExample.demoKey();
    private final byte[] nonce = new byte[12];

    /** Both curves give equal secrets of the documented sizes. */
    @Test
    void keyAgreementProducesEqualSecrets() throws Exception {
        byte[][] x25519 = ModernCryptoExample.keyAgreement("X25519");
        assertArrayEquals(x25519[0], x25519[1]);
        assertEquals(32, x25519[0].length);
        byte[][] x448 = ModernCryptoExample.keyAgreement("X448");
        assertArrayEquals(x448[0], x448[1]);
        assertEquals(56, x448[0].length);
    }

    /** Two exchanges use fresh random keys, so their secrets differ. */
    @Test
    void freshKeysGiveFreshSecrets() throws Exception {
        assertFalse(Arrays.equals(ModernCryptoExample.keyAgreement("X25519")[0],
                ModernCryptoExample.keyAgreement("X25519")[0]));
    }

    /** An unknown curve name is NoSuchAlgorithmException. */
    @Test
    void unknownCurveThrows() {
        assertThrows(NoSuchAlgorithmException.class, () -> ModernCryptoExample.keyAgreement("X99999"));
    }

    /** Encrypt then decrypt returns the plaintext; the output is 16 bytes longer (the tag). */
    @Test
    void chachaRoundTrip() throws Exception {
        byte[] plain = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] sealed = ModernCryptoExample.encrypt(key, nonce, plain);
        assertEquals(plain.length + 16, sealed.length);
        assertArrayEquals(plain, ModernCryptoExample.decrypt(key, nonce, sealed));
    }

    /** Same key and nonce give the same ciphertext (that is why a nonce must never repeat). */
    @Test
    void deterministicForSameKeyAndNonce() throws Exception {
        byte[] plain = "x".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(ModernCryptoExample.encrypt(key, nonce, plain), ModernCryptoExample.encrypt(key, nonce, plain));
    }

    /** A flipped bit fails authentication. */
    @Test
    void tamperedCiphertextRejected() throws Exception {
        byte[] sealed = ModernCryptoExample.encrypt(key, nonce, new byte[] {1, 2, 3});
        sealed[sealed.length - 1] ^= 0x01;
        assertThrows(AEADBadTagException.class, () -> ModernCryptoExample.decrypt(key, nonce, sealed));
    }

    /** The nonce must be exactly 12 bytes. */
    @Test
    void wrongNonceLengthRejected() {
        assertThrows(InvalidAlgorithmParameterException.class,
                () -> ModernCryptoExample.encrypt(key, new byte[8], new byte[1]));
    }

    /** TLS 1.3 is available; hex helper formats bytes. */
    @Test
    void tls13AndHex() throws Exception {
        assertTrue(ModernCryptoExample.supportsTls13());
        assertEquals("00ff10", ModernCryptoExample.hex(new byte[] {0, (byte) 0xff, 0x10}));
    }
}
