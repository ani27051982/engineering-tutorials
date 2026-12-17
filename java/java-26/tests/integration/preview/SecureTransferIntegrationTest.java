package integration.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.hpke.HpkeExample;
import com.tutorials.java26.hpke.HpkeExample.Sealed;
import com.tutorials.java26.preview.pem.PemExample;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end "send a secret file" scenario across three Java 26 features: the recipient publishes
 * its X25519 public key as a PEM file (PEM API, JEP 524, PREVIEW), the sender loads it lazily once
 * (lazy constants, JEP 526, PREVIEW) and seals messages with HPKE (RFC 9180, new in 26); the
 * recipient keeps its private key in a password-protected PEM file.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SecureTransferIntegrationTest {

    private static final byte[] INFO = "file-transfer v1".getBytes(StandardCharsets.UTF_8);

    @Test
    void messageSealedWithAPemPublishedKeyOpensWithThePemStoredPrivateKey(@TempDir Path dir) throws Exception {
        // Recipient: generate keys, publish the public key, store the private key encrypted.
        KeyPair recipient = HpkeExample.recipientKeys();
        Path publicPem = Files.writeString(dir.resolve("recipient.pub.pem"), PemExample.toPem(recipient.getPublic()));
        Path privatePem = Files.writeString(dir.resolve("recipient.key.pem"),
                PemExample.encryptPrivateKey(recipient.getPrivate(), "vault".toCharArray()));
        assertTrue(Files.readString(privatePem).startsWith("-----BEGIN ENCRYPTED PRIVATE KEY-----"));

        // Sender: load the public key lazily, at most once, then seal two messages.
        AtomicInteger loads = new AtomicInteger();
        LazyConstant<PublicKey> recipientKey = LazyConstant.of(() -> {
            loads.incrementAndGet();
            try {
                return PemExample.fromPem(Files.readString(publicPem), PublicKey.class);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        Sealed first = HpkeExample.seal(recipientKey.get(), INFO, "part 1".getBytes(StandardCharsets.UTF_8));
        Sealed second = HpkeExample.seal(recipientKey.get(), INFO, "part 2".getBytes(StandardCharsets.UTF_8));
        assertEquals(1, loads.get());

        // Recipient: unlock the private key and open both messages.
        PrivateKey key = PemExample.decryptPrivateKey(Files.readString(privatePem), "vault".toCharArray());
        assertArrayEquals("part 1".getBytes(StandardCharsets.UTF_8), HpkeExample.open(key, INFO, first));
        assertArrayEquals("part 2".getBytes(StandardCharsets.UTF_8), HpkeExample.open(key, INFO, second));
    }

    @Test
    void decodedPemKeyEqualsTheGeneratedOne() throws GeneralSecurityException {
        KeyPair recipient = HpkeExample.recipientKeys();
        PublicKey decoded = PemExample.fromPem(PemExample.toPem(recipient.getPublic()), PublicKey.class);
        assertEquals(recipient.getPublic(), decoded);
        assertEquals("XDH", decoded.getAlgorithm());
    }

    @Test
    void wrongVaultPasswordNeverYieldsAKey(@TempDir Path dir) throws Exception {
        KeyPair recipient = HpkeExample.recipientKeys();
        String encrypted = PemExample.encryptPrivateKey(recipient.getPrivate(), "vault".toCharArray());
        assertThrows(IllegalArgumentException.class, () -> PemExample.decryptPrivateKey(encrypted, "guess".toCharArray()));
    }
}
