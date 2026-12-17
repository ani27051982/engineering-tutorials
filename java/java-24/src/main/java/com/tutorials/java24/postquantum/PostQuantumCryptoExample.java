package com.tutorials.java24.postquantum;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.AsymmetricKey;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import javax.crypto.KEM;
import javax.crypto.SecretKey;

/**
 * Quantum-resistant cryptography in Java 24: ML-KEM (JEP 496, FIPS 203) for key encapsulation and
 * ML-DSA (JEP 497, FIPS 204) for digital signatures. Both are standard algorithms of the SunJCE /
 * SUN providers, used through the existing {@link KeyPairGenerator}, {@link KEM} (Java 21) and
 * {@link Signature} APIs.
 *
 * <p>The problem: a large quantum computer would break RSA and elliptic-curve cryptography
 * (Shor's algorithm). Data recorded today could be decrypted later ("harvest now, decrypt later"),
 * so migration has started. ML-KEM and ML-DSA are based on module lattices, believed to be secure
 * against quantum attacks, and standardised by NIST in 2024.
 *
 * <p>Parameter sets (strength grows with the number): ML-KEM-512/768/1024 (default 768) and
 * ML-DSA-44/65/87 (default 65). Keys and signatures are much larger than with elliptic curves:
 * an ML-DSA-65 signature is 3309 bytes versus 64 bytes for Ed25519.
 *
 * <p>Sizes are deterministic, so the demo prints sizes and verification results, never key bytes.
 *
 * @author Animesh Kumar Dubey
 */
public final class PostQuantumCryptoExample {

    private PostQuantumCryptoExample() {
    }

    /**
     * Generates an ML-KEM key pair for the given parameter set.
     *
     * @param parameterSet "ML-KEM-512", "ML-KEM-768" or "ML-KEM-1024"
     * @return the key pair
     * @throws GeneralSecurityException if the parameter set is unknown
     */
    public static KeyPair mlKemKeyPair(String parameterSet) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("ML-KEM");
        generator.initialize(new NamedParameterSpec(parameterSet));
        return generator.generateKeyPair();
    }

    /**
     * Full KEM round trip: the sender encapsulates against the public key and gets (secret,
     * ciphertext); the receiver decapsulates the ciphertext with the private key and gets the
     * same secret.
     *
     * @param keyPair the receiver's ML-KEM key pair
     * @return the ciphertext length, and whether both sides derived the same 32-byte secret
     * @throws GeneralSecurityException on failure
     */
    public static String kemRoundTrip(KeyPair keyPair) throws GeneralSecurityException {
        KEM kem = KEM.getInstance("ML-KEM");
        KEM.Encapsulated sent = kem.newEncapsulator(keyPair.getPublic()).encapsulate();
        SecretKey received = kem.newDecapsulator(keyPair.getPrivate()).decapsulate(sent.encapsulation());
        boolean same = MessageDigest.isEqual(sent.key().getEncoded(), received.getEncoded());
        return "ciphertext " + sent.encapsulation().length + " bytes, shared secret "
                + received.getEncoded().length + " bytes, equal=" + same;
    }

    /**
     * Name of the parameter set of a key (keys know their parameters via {@link AsymmetricKey}).
     *
     * @param key an ML-KEM or ML-DSA key
     * @return e.g. "ML-DSA-65"
     */
    public static String parameterSetOf(java.security.Key key) {
        if (key instanceof AsymmetricKey asymmetric && asymmetric.getParams() instanceof NamedParameterSpec named) {
            return named.getName();
        }
        throw new IllegalArgumentException("not a named-parameter key: " + key.getAlgorithm());
    }

    /**
     * Signs a message with ML-DSA.
     *
     * @param keyPair an ML-DSA key pair
     * @param message the message
     * @return the signature
     * @throws GeneralSecurityException on failure
     */
    public static byte[] sign(KeyPair keyPair, String message) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("ML-DSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(message.getBytes(StandardCharsets.UTF_8));
        return signer.sign();
    }

    /**
     * Verifies an ML-DSA signature.
     *
     * @param keyPair the signer's key pair (only the public key is used)
     * @param message the message
     * @param signature the signature
     * @return true if valid
     * @throws GeneralSecurityException on failure
     */
    public static boolean verify(KeyPair keyPair, String message, byte[] signature) throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("ML-DSA");
        verifier.initVerify(keyPair.getPublic());
        verifier.update(message.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(signature);
    }

    /**
     * Generates an ML-DSA key pair; the algorithm name may already carry the parameter set.
     *
     * @param algorithm "ML-DSA" (default ML-DSA-65) or "ML-DSA-44"/"ML-DSA-65"/"ML-DSA-87"
     * @return the key pair
     * @throws GeneralSecurityException if unknown
     */
    public static KeyPair mlDsaKeyPair(String algorithm) throws GeneralSecurityException {
        return KeyPairGenerator.getInstance(algorithm).generateKeyPair();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Post-quantum ML-KEM (JEP 496) and ML-DSA (JEP 497), standard in Java 24 ==");
        try {
            KeyPair defaultKem = KeyPairGenerator.getInstance("ML-KEM").generateKeyPair();
            out.println("default ML-KEM parameter set: " + parameterSetOf(defaultKem.getPublic()));
            for (String set : new String[] {"ML-KEM-512", "ML-KEM-768", "ML-KEM-1024"}) {
                out.println(set + ": " + kemRoundTrip(mlKemKeyPair(set)));
            }
            KeyPair dsa = mlDsaKeyPair("ML-DSA");
            byte[] signature = sign(dsa, "release notes");
            out.println("default ML-DSA parameter set: " + parameterSetOf(dsa.getPublic()) + ", signature " + signature.length + " bytes");
            out.println("verify original message: " + verify(dsa, "release notes", signature));
            out.println("verify tampered message: " + verify(dsa, "release notes!", signature));
            for (String set : new String[] {"ML-DSA-44", "ML-DSA-87"}) {
                out.println(set + " signature " + sign(mlDsaKeyPair(set), "x").length + " bytes");
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
