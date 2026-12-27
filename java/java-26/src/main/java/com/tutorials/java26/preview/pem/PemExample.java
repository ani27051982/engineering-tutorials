package com.tutorials.java26.preview.pem;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.DEREncodable;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PEMDecoder;
import java.security.PEMEncoder;
import java.security.PEM;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * PEM encodings of cryptographic objects (JEP 524, PREVIEW in Java 26, second preview; first
 * previewed in Java 25 as JEP 470): {@link PEMEncoder} and {@link PEMDecoder} convert keys,
 * certificates and CRLs to and from the familiar text format
 * <pre>
 * -----BEGIN PUBLIC KEY-----
 * MCowBQYDK2VwAyEA...
 * -----END PUBLIC KEY-----
 * </pre>
 *
 * <p>The problem it solves: PEM is how keys travel (OpenSSL, Let's Encrypt, Kubernetes secrets),
 * but Java only had the binary DER forms. Everyone wrote the same fragile code: strip the
 * BEGIN/END lines, Base64-decode, pick the right {@code KeySpec}, call a {@code KeyFactory}.
 * Encrypted private keys were even harder. Now:
 * <ul>
 *   <li>{@code PEMEncoder.of().encodeToString(key)} gives the PEM text;</li>
 *   <li>{@code PEMEncoder.of().withEncryption(password)} writes ENCRYPTED PRIVATE KEY;</li>
 *   <li>{@code PEMDecoder.of().decode(text, PublicKey.class)} parses, picking the algorithm;</li>
 *   <li>{@link PEM} (called {@code PEMRecord} in Java 25) carries PEM types the JDK does not
 *       understand, plus any text before the BEGIN line ("leading data"); its {@code decode()}
 *       returns the Base64-decoded bytes and {@code decode(text, PEM.class)} gives the raw PEM
 *       of any type, known or not;</li>
 *   <li>a {@link KeyPair} is encoded in one go (as a PKCS#8 v2 "PRIVATE KEY" that also carries
 *       the public key); new in the second preview: {@code withEncryption} accepts it too.</li>
 * </ul>
 * The encoder separates lines with {@code \r\n}, so compare PEM text line by line.
 * The demo uses a fixed Ed25519 key pair (RFC 8032, test 1), so its PEM text is reproducible.
 * [PREVIEW in Java 26, JEP 524]
 *
 * @author Animesh Kumar Dubey
 */
public final class PemExample {

    private static final HexFormat HEX = HexFormat.of();

    /** X.509 SubjectPublicKeyInfo of the RFC 8032 test 1 Ed25519 public key. */
    public static final byte[] ED25519_PUBLIC_DER = HEX.parseHex(
            "302a300506032b6570032100" + "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");

    /** PKCS#8 PrivateKeyInfo of the RFC 8032 test 1 Ed25519 private key. */
    public static final byte[] ED25519_PRIVATE_DER = HEX.parseHex(
            "302e020100300506032b657004220420" + "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");

    private PemExample() {
    }

    /**
     * The fixed Ed25519 public key as a {@link PublicKey}.
     *
     * @return the key
     * @throws GeneralSecurityException if the JDK cannot build it
     */
    public static PublicKey samplePublicKey() throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(ED25519_PUBLIC_DER));
    }

    /**
     * The fixed Ed25519 private key as a {@link PrivateKey}.
     *
     * @return the key
     * @throws GeneralSecurityException if the JDK cannot build it
     */
    public static PrivateKey samplePrivateKey() throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(ED25519_PRIVATE_DER));
    }

    /**
     * Encodes any supported object (key, key pair, certificate, CRL, PEM) as PEM text.
     *
     * @param object the object
     * @return PEM text with BEGIN/END lines
     */
    public static String toPem(DEREncodable object) {
        return PEMEncoder.of().encodeToString(object);
    }

    /**
     * Decodes PEM text into the requested type.
     *
     * @param pem the PEM text
     * @param type e.g. {@code PublicKey.class}
     * @param <T> the requested type
     * @return the decoded object
     * @throws IllegalArgumentException if the text is not valid PEM
     * @throws ClassCastException if the PEM holds another kind of object
     */
    public static <T extends DEREncodable> T fromPem(String pem, Class<T> type) {
        return PEMDecoder.of().decode(pem, type);
    }

    /**
     * Encrypts a private key with a password (PBES2, default algorithm from the
     * {@code jdk.epkcs8.defaultAlgorithm} security property) and returns the PEM text.
     *
     * @param key private key
     * @param password the password
     * @return "-----BEGIN ENCRYPTED PRIVATE KEY-----..." text (random salt, so not reproducible)
     */
    public static String encryptPrivateKey(PrivateKey key, char[] password) {
        return PEMEncoder.of().withEncryption(password).encodeToString(key);
    }

    /**
     * Decrypts an encrypted PEM private key.
     *
     * @param pem ENCRYPTED PRIVATE KEY text
     * @param password the password
     * @return the private key
     * @throws IllegalArgumentException if the password is wrong
     */
    public static PrivateKey decryptPrivateKey(String pem, char[] password) {
        return PEMDecoder.of().withDecryption(password).decode(pem, PrivateKey.class);
    }

    /**
     * Round trip of a freshly generated EC key, to show the decoder picks the right algorithm.
     *
     * @return the decoded key's algorithm and whether it equals the original
     * @throws GeneralSecurityException if EC is unavailable
     */
    public static String ecRoundTrip() throws GeneralSecurityException {
        PublicKey original = KeyPairGenerator.getInstance("EC").generateKeyPair().getPublic();
        PublicKey decoded = fromPem(toPem(original), PublicKey.class);
        return decoded.getAlgorithm() + " equal=" + decoded.equals(original);
    }

    /**
     * Prints the walkthrough. [PREVIEW in Java 26, JEP 524]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== PEM encodings of cryptographic objects [PREVIEW in Java 26, JEP 524] ==");
        try {
            PublicKey publicKey = samplePublicKey();
            String publicPem = toPem(publicKey);
            // The encoder ends lines with \r\n; print line by line so the output is plain \n.
            publicPem.lines().forEach(out::println);
            out.println("decoded back equals original: " + fromPem(publicPem, PublicKey.class).equals(publicKey));
            String privatePem = toPem(samplePrivateKey());
            out.println("private key PEM first line: " + privatePem.lines().findFirst().orElse(""));
            String encrypted = encryptPrivateKey(samplePrivateKey(), "s3cret".toCharArray());
            out.println("encrypted PEM first line: " + encrypted.lines().findFirst().orElse(""));
            out.println("decrypts to the same key: " + decryptPrivateKey(encrypted, "s3cret".toCharArray()).equals(samplePrivateKey()));
            out.println("generated EC key round trip: " + ecRoundTrip());
            String pairPem = toPem(new KeyPair(publicKey, samplePrivateKey()));
            out.println("KeyPair PEM first line: " + pairPem.lines().findFirst().orElse(""));
            out.println("any PEM as raw PEM: type=" + fromPem(publicPem, PEM.class).type()
                    + ", DER bytes=" + fromPem(publicPem, PEM.class).decode().length);
            PEM custom = new PEM("TUTORIAL NOTE",
                    Base64.getEncoder().encodeToString("hello pem".getBytes(StandardCharsets.UTF_8)));
            String customPem = toPem(custom);
            DEREncodable decoded = PEMDecoder.of().decode("leading text\n" + customPem);
            if (decoded instanceof PEM pem) {
                out.println("unknown type decodes to PEM: type=" + pem.type()
                        + " content=" + new String(pem.decode(), StandardCharsets.UTF_8)
                        + " leadingData=" + new String(pem.leadingData(), StandardCharsets.UTF_8).strip());
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console (needs --enable-preview).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
