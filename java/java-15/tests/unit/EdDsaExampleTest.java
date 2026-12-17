package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.eddsa.EdDsaExample;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link EdDsaExample}: the RFC 8032 test vector, sign/verify round trips,
 * tampering, wrong keys, and the hex helpers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EdDsaExampleTest {

    @Test
    void rfc8032TestVectorOne() throws Exception {
        PrivateKey key = EdDsaExample.privateKeyFromRaw(EdDsaExample.RFC_SECRET_KEY);
        assertEquals(EdDsaExample.RFC_SIGNATURE, EdDsaExample.toHex(EdDsaExample.sign(key, new byte[0])));
    }

    @Test
    void rfcPublicKeyVerifiesRfcSignature() throws Exception {
        PublicKey key = EdDsaExample.publicKeyFromRaw(EdDsaExample.RFC_PUBLIC_KEY);
        assertTrue(EdDsaExample.verify(key, new byte[0], EdDsaExample.fromHex(EdDsaExample.RFC_SIGNATURE)));
    }

    @Test
    void signaturesAreDeterministic() throws Exception {
        KeyPair pair = EdDsaExample.newKeyPair();
        byte[] message = "same".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(EdDsaExample.sign(pair.getPrivate(), message), EdDsaExample.sign(pair.getPrivate(), message));
    }

    @Test
    void tamperedMessageOrWrongKeyFails() throws Exception {
        KeyPair alice = EdDsaExample.newKeyPair();
        KeyPair bob = EdDsaExample.newKeyPair();
        byte[] message = "pay 10".getBytes(StandardCharsets.UTF_8);
        byte[] signature = EdDsaExample.sign(alice.getPrivate(), message);
        assertTrue(EdDsaExample.verify(alice.getPublic(), message, signature));
        assertFalse(EdDsaExample.verify(alice.getPublic(), "pay 99".getBytes(StandardCharsets.UTF_8), signature));
        assertFalse(EdDsaExample.verify(bob.getPublic(), message, signature));
    }

    @Test
    void keysUseTheEdDsaAlgorithmName() throws Exception {
        KeyPair pair = EdDsaExample.newKeyPair();
        assertEquals("EdDSA", pair.getPublic().getAlgorithm());
        assertEquals(64, EdDsaExample.sign(pair.getPrivate(), new byte[]{1}).length);
    }

    /** An RSA key cannot be used with the Ed25519 signature algorithm. */
    @Test
    void rejectsNonEdwardsKeys() throws Exception {
        PrivateKey rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        assertThrows(InvalidKeyException.class, () -> EdDsaExample.sign(rsa, new byte[0]));
    }

    @Test
    void hexHelpersRoundTripAndValidate() {
        assertEquals("00ff10", EdDsaExample.toHex(EdDsaExample.fromHex("00FF10")));
        assertThrows(IllegalArgumentException.class, () -> EdDsaExample.fromHex("abc"));
        assertThrows(IllegalArgumentException.class, () -> EdDsaExample.fromHex("zz"));
    }
}
