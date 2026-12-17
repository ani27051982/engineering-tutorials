package unit.preview;

import static com.tutorials.java24.preview.kdf.KeyDerivationExample.RFC5869_IKM;
import static com.tutorials.java24.preview.kdf.KeyDerivationExample.RFC5869_INFO;
import static com.tutorials.java24.preview.kdf.KeyDerivationExample.RFC5869_SALT;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.kdf.KeyDerivationExample;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.KDF;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link KeyDerivationExample} (JEP 478, PREVIEW in Java 24, first preview): the
 * RFC 5869 test vector, the two-step
 * form, key derivation and the error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KeyDerivationTest {

    private static final HexFormat HEX = HexFormat.of();

    @Test
    void matchesRfc5869TestCase1() throws Exception {
        assertEquals(KeyDerivationExample.RFC5869_OKM,
                HEX.formatHex(KeyDerivationExample.hkdfSha256(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 42)));
    }

    @Test
    void extractOnlyGivesThePrk() throws Exception {
        assertEquals(KeyDerivationExample.RFC5869_PRK, HEX.formatHex(KeyDerivationExample.extractOnly(RFC5869_IKM, RFC5869_SALT)));
    }

    @Test
    void twoStepsEqualOneStep() throws Exception {
        assertArrayEquals(KeyDerivationExample.hkdfSha256(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 42),
                KeyDerivationExample.extractThenExpandSeparately(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 42));
    }

    @Test
    void expandOnlyFromRawPrkBytes() throws Exception {
        byte[] prk = KeyDerivationExample.extractOnly(RFC5869_IKM, RFC5869_SALT);
        byte[] okm = KDF.getInstance("HKDF-SHA256").deriveData(
                javax.crypto.spec.HKDFParameterSpec.expandOnly(KeyDerivationExample.asKey(prk), RFC5869_INFO, 42));
        assertEquals(KeyDerivationExample.RFC5869_OKM, HEX.formatHex(okm));
    }

    @Test
    void derivesA256BitAesKey() throws Exception {
        SecretKey key = KeyDerivationExample.deriveAesKey(RFC5869_IKM, "purpose");
        assertEquals("AES", key.getAlgorithm());
        assertEquals(32, key.getEncoded().length);
    }

    @Test
    void differentPurposesGiveUnrelatedKeys() throws Exception {
        byte[] a = KeyDerivationExample.deriveAesKey(RFC5869_IKM, "encryption").getEncoded();
        byte[] b = KeyDerivationExample.deriveAesKey(RFC5869_IKM, "authentication").getEncoded();
        assertFalse(Arrays.equals(a, b));
    }

    @Test
    void outputLongerThan255BlocksIsRejected() {
        assertThrows(InvalidAlgorithmParameterException.class,
                () -> KeyDerivationExample.hkdfSha256(RFC5869_IKM, RFC5869_SALT, RFC5869_INFO, 255 * 32 + 1));
    }

    @Test
    void unknownKdfAlgorithmIsRejected() {
        assertThrows(NoSuchAlgorithmException.class, () -> KDF.getInstance("HKDF-MD5"));
    }
}
