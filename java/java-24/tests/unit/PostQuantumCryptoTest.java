package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.postquantum.PostQuantumCryptoExample;
import java.security.InvalidAlgorithmParameterException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.NamedParameterSpec;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PostQuantumCryptoExample}: ML-KEM key encapsulation (JEP 496) and ML-DSA
 * signatures (JEP 497), both standard in Java 24. Sizes are fixed by FIPS 203 and FIPS 204, so
 * they make good exact assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PostQuantumCryptoTest {

    @ParameterizedTest(name = "{0}: ciphertext {1} bytes")
    @CsvSource({"ML-KEM-512, 768", "ML-KEM-768, 1088", "ML-KEM-1024, 1568"})
    void everyMlKemParameterSetAgreesOnA32ByteSecret(String parameterSet, int ciphertextBytes) throws Exception {
        KeyPair pair = PostQuantumCryptoExample.mlKemKeyPair(parameterSet);
        assertEquals(parameterSet, PostQuantumCryptoExample.parameterSetOf(pair.getPublic()));
        assertEquals("ciphertext " + ciphertextBytes + " bytes, shared secret 32 bytes, equal=true",
                PostQuantumCryptoExample.kemRoundTrip(pair));
    }

    @Test
    void defaultMlKemIs768() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
        assertEquals("ML-KEM-768", PostQuantumCryptoExample.parameterSetOf(pair.getPrivate()));
    }

    @Test
    void unknownParameterSetIsRejected() {
        assertThrows(InvalidAlgorithmParameterException.class, () -> PostQuantumCryptoExample.mlKemKeyPair("ML-KEM-2048"));
    }

    @Test
    void mlDsaSignatureVerifiesAndDetectsTampering() throws Exception {
        KeyPair pair = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA");
        byte[] signature = PostQuantumCryptoExample.sign(pair, "pay 10 EUR");
        assertTrue(PostQuantumCryptoExample.verify(pair, "pay 10 EUR", signature));
        assertFalse(PostQuantumCryptoExample.verify(pair, "pay 99 EUR", signature));
    }

    @ParameterizedTest(name = "{0}: signature {1} bytes")
    @CsvSource({"ML-DSA-44, 2420", "ML-DSA-65, 3309", "ML-DSA-87, 4627"})
    void mlDsaSignatureSizes(String algorithm, int signatureBytes) throws Exception {
        KeyPair pair = PostQuantumCryptoExample.mlDsaKeyPair(algorithm);
        assertEquals(signatureBytes, PostQuantumCryptoExample.sign(pair, "m").length);
    }

    @Test
    void signatureFromAnotherKeyDoesNotVerify() throws Exception {
        KeyPair alice = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA");
        KeyPair mallory = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA");
        assertFalse(PostQuantumCryptoExample.verify(alice, "hello", PostQuantumCryptoExample.sign(mallory, "hello")));
    }

    @Test
    void parameterSetOfRejectsKeysWithoutNamedParameters() throws Exception {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(1024);
        KeyPair pair = rsa.generateKeyPair();
        assertThrows(IllegalArgumentException.class, () -> PostQuantumCryptoExample.parameterSetOf(pair.getPublic()));
        // NamedParameterSpec gained constants for the new algorithms in Java 24.
        assertEquals("ML-KEM-768", NamedParameterSpec.ML_KEM_768.getName());
    }
}
