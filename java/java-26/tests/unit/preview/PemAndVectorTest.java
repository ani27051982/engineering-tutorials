package unit.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.preview.pem.PemExample;
import com.tutorials.java26.preview.vectorapi.VectorApiExample;
import java.security.KeyPair;
import java.security.PEM;
import java.security.PEMDecoder;
import java.security.PEMEncoder;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the PEM API (JEP 524, PREVIEW in Java 26) and the Vector API (JEP 529,
 * INCUBATOR in Java 26).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PemAndVectorTest {

    /** PEMEncoder / PEMDecoder / PEM. */
    @Nested
    class Pem {

        @Test
        void publicKeyEncodesToTheWellKnownPemText() throws Exception {
            String expected = """
                    -----BEGIN PUBLIC KEY-----
                    MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=
                    -----END PUBLIC KEY-----
                    """;
            // Compare line by line: the encoder's line separator is an implementation detail.
            assertEquals(expected.lines().toList(), PemExample.toPem(PemExample.samplePublicKey()).lines().toList());
        }

        @Test
        void decodesBackToAnEqualKey() throws Exception {
            PublicKey key = PemExample.samplePublicKey();
            assertEquals(key, PemExample.fromPem(PemExample.toPem(key), PublicKey.class));
        }

        @Test
        void wrongRequestedTypeIsAClassCastException() throws Exception {
            String pem = PemExample.toPem(PemExample.samplePublicKey());
            assertThrows(ClassCastException.class, () -> PemExample.fromPem(pem, PrivateKey.class));
        }

        @Test
        void garbageIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> PemExample.fromPem("not pem at all", PublicKey.class));
        }

        @Test
        void encryptedKeyNeedsTheRightPassword() throws Exception {
            String encrypted = PemExample.encryptPrivateKey(PemExample.samplePrivateKey(), "right".toCharArray());
            assertTrue(encrypted.startsWith("-----BEGIN ENCRYPTED PRIVATE KEY-----"));
            assertEquals(PemExample.samplePrivateKey(), PemExample.decryptPrivateKey(encrypted, "right".toCharArray()));
            assertThrows(IllegalArgumentException.class, () -> PemExample.decryptPrivateKey(encrypted, "wrong".toCharArray()));
        }

        @Test
        void unknownTypesComeBackAsPem() {
            String pem = "-----BEGIN MY THING-----\nAQID\n-----END MY THING-----\n";
            PEM decoded = assertInstanceOf(PEM.class, PEMDecoder.of().decode(pem));
            assertEquals("MY THING", decoded.type());
            assertArrayEquals(new byte[] {1, 2, 3}, decoded.decode()); // decode(): the Base64 content as bytes
        }

        @Test
        void anyPemCanBeReadAsRawPem() throws Exception {
            String pem = PemExample.toPem(PemExample.samplePublicKey());
            PEM raw = PemExample.fromPem(pem, PEM.class);
            assertEquals("PUBLIC KEY", raw.type());
            assertArrayEquals(PemExample.ED25519_PUBLIC_DER, raw.decode());
        }

        @Test
        void keyPairEncodesAsOnePrivateKeyBlock() throws Exception {
            String pem = PemExample.toPem(new KeyPair(PemExample.samplePublicKey(), PemExample.samplePrivateKey()));
            assertEquals("-----BEGIN PRIVATE KEY-----", pem.lines().findFirst().orElseThrow());
        }

        /** New in the second preview; Java 25 answers "Can only encrypt a PrivateKey". */
        @Test
        void keyPairCanBeEncrypted() throws Exception {
            String pem = PEMEncoder.of().withEncryption("pw".toCharArray())
                    .encodeToString(new KeyPair(PemExample.samplePublicKey(), PemExample.samplePrivateKey()));
            assertTrue(pem.startsWith("-----BEGIN ENCRYPTED PRIVATE KEY-----"), pem);
            KeyPair back = PEMDecoder.of().withDecryption("pw".toCharArray()).decode(pem, KeyPair.class);
            assertEquals(PemExample.samplePublicKey(), back.getPublic());
            assertEquals(PemExample.samplePrivateKey().getAlgorithm(), back.getPrivate().getAlgorithm());
        }

        @Test
        void generatedEcKeyRoundTrips() throws Exception {
            assertEquals("EC equal=true", PemExample.ecRoundTrip());
        }
    }

    /** IntVector add and dot product. */
    @Nested
    class Vector {

        @Test
        void addMatchesScalarCodeForEveryLength() {
            for (int n = 0; n <= 37; n++) { // covers lengths below, at and above any lane count
                int[] a = IntStream.range(0, n).toArray();
                int[] b = IntStream.range(0, n).map(i -> i * 3).toArray();
                int[] expected = IntStream.range(0, n).map(i -> a[i] + b[i]).toArray();
                assertArrayEquals(expected, VectorApiExample.add(a, b), "length " + n);
            }
        }

        @Test
        void dotMatchesScalarCode() {
            int[] a = IntStream.rangeClosed(1, 100).toArray();
            long expected = IntStream.rangeClosed(1, 100).mapToLong(i -> (long) i * i).sum();
            assertEquals(expected, VectorApiExample.dot(a, a));
        }

        @Test
        void dotDoesNotOverflowInTheLanes() {
            // 100_000 * 100_000 = 10^10 is far above Integer.MAX_VALUE, and so is MIN_VALUE squared (2^62).
            for (int n = 0; n <= 37; n++) { // vector loop only, tail only, and both
                int[] big = IntStream.range(0, n).map(i -> i % 2 == 0 ? 100_000 : -100_000).toArray();
                assertEquals(n * 10_000_000_000L, VectorApiExample.dot(big, big), "length " + n);
                for (int at = 0; at < n; at++) { // the extreme value in every lane once
                    int[] extreme = new int[n];
                    extreme[at] = Integer.MIN_VALUE;
                    assertEquals(1L << 62, VectorApiExample.dot(extreme, extreme), "length " + n + ", index " + at);
                }
            }
        }

        @Test
        void dotMatchesScalarCodeOverTheWholeIntRange() {
            Random random = new Random(42);
            for (int n = 0; n <= 37; n++) {
                int[] a = random.ints(n).toArray();
                int[] b = random.ints(n).toArray();
                long expected = IntStream.range(0, n).mapToLong(i -> (long) a[i] * b[i]).sum();
                assertEquals(expected, VectorApiExample.dot(a, b), "length " + n);
            }
        }

        @Test
        void mismatchedLengthsAreRejected() {
            assertThrows(IllegalArgumentException.class, () -> VectorApiExample.add(new int[2], new int[3]));
            assertThrows(IllegalArgumentException.class, () -> VectorApiExample.dot(new int[2], new int[3]));
        }
    }
}
