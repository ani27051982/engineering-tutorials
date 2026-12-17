package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.postquantum.PostQuantumCryptoExample;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.SignatureException;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KEM;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An authenticated post-quantum key exchange built only from standard Java 24 APIs:
 * <ol>
 *   <li>the server owns a long-term ML-DSA key (JEP 497) that clients already trust;</li>
 *   <li>per session it creates a fresh ML-KEM key pair (JEP 496) and signs the public key, so a
 *       man in the middle cannot swap in his own;</li>
 *   <li>the client verifies the signature, encapsulates a shared secret and encrypts a message
 *       with AES-GCM keyed by that secret.</li>
 * </ol>
 * (In real protocols the shared secret goes through a KDF first; the KDF API is still a preview in
 * Java 24, see {@code integration.preview.SecureMessagingIntegrationTest}.)
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class PostQuantumHandshakeIntegrationTest {

    /** What the server sends: its session KEM public key and the ML-DSA signature over it. */
    private record ServerHello(KeyPair sessionKeys, byte[] signature) {
    }

    /** What the client sends back: the KEM ciphertext, the GCM nonce and the encrypted request. */
    private record ClientMessage(byte[] encapsulation, byte[] nonce, byte[] ciphertext) {
    }

    private static ServerHello serverHello(KeyPair identity) throws Exception {
        KeyPair session = PostQuantumCryptoExample.mlKemKeyPair("ML-KEM-768");
        Signature signer = Signature.getInstance("ML-DSA");
        signer.initSign(identity.getPrivate());
        signer.update(session.getPublic().getEncoded()); // sign the X.509 encoding of the KEM key
        return new ServerHello(session, signer.sign());
    }

    private static ClientMessage client(java.security.PublicKey trustedIdentity, ServerHello hello, String request) throws Exception {
        Signature verifier = Signature.getInstance("ML-DSA");
        verifier.initVerify(trustedIdentity);
        verifier.update(hello.sessionKeys().getPublic().getEncoded());
        if (!verifier.verify(hello.signature())) {
            throw new SignatureException("server key not signed by the trusted identity");
        }
        KEM.Encapsulated encapsulated = KEM.getInstance("ML-KEM").newEncapsulator(hello.sessionKeys().getPublic()).encapsulate();
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encapsulated.key().getEncoded(), "AES"), new GCMParameterSpec(128, nonce));
        return new ClientMessage(encapsulated.encapsulation(), nonce, cipher.doFinal(request.getBytes(StandardCharsets.UTF_8)));
    }

    private static String serverReceive(KeyPair sessionKeys, ClientMessage message) throws Exception {
        SecretKey shared = KEM.getInstance("ML-KEM").newDecapsulator(sessionKeys.getPrivate()).decapsulate(message.encapsulation());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(shared.getEncoded(), "AES"), new GCMParameterSpec(128, message.nonce()));
        return new String(cipher.doFinal(message.ciphertext()), StandardCharsets.UTF_8);
    }

    @Test
    void clientAndServerAgreeAndExchangeAnEncryptedRequest() throws Exception {
        KeyPair identity = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA-65");
        ServerHello hello = serverHello(identity);
        ClientMessage message = client(identity.getPublic(), hello, "GET /balance");
        assertEquals("GET /balance", serverReceive(hello.sessionKeys(), message));
    }

    @Test
    void swappedSessionKeyIsDetectedByTheSignature() throws Exception {
        KeyPair identity = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA-65");
        ServerHello genuine = serverHello(identity);
        // An attacker replaces the session key but cannot produce a matching signature.
        ServerHello forged = new ServerHello(PostQuantumCryptoExample.mlKemKeyPair("ML-KEM-768"), genuine.signature());
        assertThrows(SignatureException.class, () -> client(identity.getPublic(), forged, "GET /balance"));
    }

    @Test
    void tamperedCiphertextFailsAuthentication() throws Exception {
        KeyPair identity = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA-65");
        ServerHello hello = serverHello(identity);
        ClientMessage message = client(identity.getPublic(), hello, "transfer 10");
        message.ciphertext()[0] ^= 1; // flip one bit in transit
        assertThrows(AEADBadTagException.class, () -> serverReceive(hello.sessionKeys(), message));
    }

    @Test
    void everySessionUsesAFreshSecret() throws Exception {
        KeyPair identity = PostQuantumCryptoExample.mlDsaKeyPair("ML-DSA-65");
        ServerHello hello = serverHello(identity);
        ClientMessage first = client(identity.getPublic(), hello, "same request");
        ClientMessage second = client(identity.getPublic(), hello, "same request");
        // Fresh encapsulation (and nonce) each time: identical requests never look identical.
        assertFalse(java.util.Arrays.equals(first.ciphertext(), second.ciphertext()));
    }
}
