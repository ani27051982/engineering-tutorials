package com.tutorials.java15.eddsa;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.EdECPrivateKey;
import java.security.spec.EdECPrivateKeySpec;
import java.security.spec.NamedParameterSpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * Edwards-Curve Digital Signature Algorithm, EdDSA (JEP 339, STANDARD in Java 15).
 *
 * <p>EdDSA (RFC 8032) with the curves Ed25519 and Ed448 is a modern signature scheme: small keys
 * (32 bytes for Ed25519), small signatures (64 bytes), fast, and <b>deterministic</b>: signing the
 * same message with the same key always gives the same signature, so there is no per-signature
 * random number that a weak RNG could leak (the classic ECDSA failure).
 *
 * <p>Java 15 adds it to the SunEC provider under the standard JCA names {@code "Ed25519"},
 * {@code "Ed448"} and {@code "EdDSA"}, with new key interfaces ({@link EdECPrivateKey},
 * {@code EdECPublicKey}) and key specs ({@link EdECPrivateKeySpec}, {@code EdECPublicKeySpec}).
 * Code uses the same {@link KeyPairGenerator} / {@link Signature} pattern as for RSA or ECDSA.
 *
 * <p>The demo uses the official test vector "TEST 1" from RFC 8032 section 7.1, so its output can
 * be checked against the RFC.
 *
 * @author Animesh Kumar Dubey
 */
public final class EdDsaExample {

    /** RFC 8032, 7.1, TEST 1: the 32-byte secret key. */
    public static final String RFC_SECRET_KEY = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
    /** RFC 8032, 7.1, TEST 1: the matching 32-byte public key. */
    public static final String RFC_PUBLIC_KEY = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a";
    /** RFC 8032, 7.1, TEST 1: the signature of the EMPTY message. */
    public static final String RFC_SIGNATURE = "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
            + "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b";

    /**
     * DER prefix of an X.509 SubjectPublicKeyInfo for Ed25519 (OID 1.3.101.112); the raw 32-byte
     * key follows it. This is how keys are usually exchanged (PEM files, certificates).
     */
    private static final String X509_ED25519_PREFIX = "302a300506032b6570032100";

    private EdDsaExample() {
    }

    /**
     * Generates a fresh random Ed25519 key pair.
     *
     * @return a new key pair
     * @throws GeneralSecurityException if the provider lacks Ed25519 (never on JDK 15+)
     */
    public static KeyPair newKeyPair() throws GeneralSecurityException {
        // "Ed25519" selects the curve directly; "EdDSA" + initialize(NamedParameterSpec.ED25519) is equivalent.
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    /**
     * Signs a message.
     *
     * @param key     the private key
     * @param message the message bytes
     * @return the 64-byte signature
     * @throws GeneralSecurityException on a bad key
     */
    public static byte[] sign(PrivateKey key, byte[] message) throws GeneralSecurityException {
        // "Ed25519" fixes the curve; a key for the other curve (Ed448) would be rejected.
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(message);
        return signer.sign();
    }

    /**
     * Verifies a signature.
     *
     * @param key       the public key
     * @param message   the message bytes
     * @param signature the signature to check
     * @return true when the signature is valid for this key and message
     * @throws GeneralSecurityException on a bad key
     */
    public static boolean verify(PublicKey key, byte[] message, byte[] signature) throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update(message);
        return verifier.verify(signature);
    }

    /**
     * Builds an Ed25519 private key from its raw 32 bytes using the new {@link EdECPrivateKeySpec}.
     *
     * @param rawHex 64 hex characters
     * @return the private key
     * @throws GeneralSecurityException if the bytes are not a valid key
     */
    public static PrivateKey privateKeyFromRaw(String rawHex) throws GeneralSecurityException {
        EdECPrivateKeySpec spec = new EdECPrivateKeySpec(NamedParameterSpec.ED25519, fromHex(rawHex));
        return KeyFactory.getInstance("Ed25519").generatePrivate(spec);
    }

    /**
     * Builds an Ed25519 public key from its raw 32 bytes by wrapping them in the standard
     * X.509 encoding (the usual exchange format).
     *
     * @param rawHex 64 hex characters
     * @return the public key
     * @throws GeneralSecurityException if the bytes are not a valid key
     */
    public static PublicKey publicKeyFromRaw(String rawHex) throws GeneralSecurityException {
        X509EncodedKeySpec spec = new X509EncodedKeySpec(fromHex(X509_ED25519_PREFIX + rawHex));
        return KeyFactory.getInstance("Ed25519").generatePublic(spec);
    }

    /**
     * Converts bytes to lower-case hex (Java 17 adds {@code java.util.HexFormat}; Java 15 has none).
     *
     * @param bytes any bytes
     * @return the hex string
     */
    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * Converts hex to bytes.
     *
     * @param hex an even number of hex digits
     * @return the bytes
     * @throws IllegalArgumentException on odd length or a non-hex character
     */
    public static byte[] fromHex(String hex) {
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException("hex string must have an even length");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("not a hex digit at index " + (2 * i));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /**
     * Prints a deterministic walkthrough based on the RFC 8032 test vector.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== EdDSA signatures (JEP 339, standard in Java 15) ==");
        try {
            PrivateKey rfcPrivate = privateKeyFromRaw(RFC_SECRET_KEY);
            PublicKey rfcPublic = publicKeyFromRaw(RFC_PUBLIC_KEY);
            out.println("key algorithm            = " + rfcPrivate.getAlgorithm());
            out.println("curve (NamedParameterSpec) = " + ((EdECPrivateKey) rfcPrivate).getParams().getName());
            byte[] signature = sign(rfcPrivate, new byte[0]);
            out.println("signature length         = " + signature.length + " bytes");
            out.println("signature of \"\" (RFC 8032 TEST 1):");
            out.println("  " + toHex(signature).substring(0, 64));
            out.println("  " + toHex(signature).substring(64));
            out.println("matches the RFC          = " + toHex(signature).equals(RFC_SIGNATURE));
            out.println("deterministic (sign again, same bytes) = "
                    + toHex(sign(rfcPrivate, new byte[0])).equals(toHex(signature)));
            out.println("verify with RFC public key = " + verify(rfcPublic, new byte[0], signature));

            // A fresh random key pair: values differ per run, so only print the outcomes.
            KeyPair pair = newKeyPair();
            byte[] message = "transfer 100 to alice".getBytes(StandardCharsets.UTF_8);
            byte[] sig = sign(pair.getPrivate(), message);
            out.println("random key pair: verify original message = " + verify(pair.getPublic(), message, sig));
            byte[] tampered = "transfer 900 to alice".getBytes(StandardCharsets.UTF_8);
            out.println("random key pair: verify tampered message = " + verify(pair.getPublic(), tampered, sig));
            out.println("RFC public key on random signature       = " + verify(rfcPublic, message, sig));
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
