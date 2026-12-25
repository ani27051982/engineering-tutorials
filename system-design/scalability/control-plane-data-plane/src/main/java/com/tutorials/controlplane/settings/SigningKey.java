package com.tutorials.controlplane.settings;

import com.tutorials.controlplane.support.Hashing;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * The key pair of a publisher (Ed25519). Only the control plane has it. The data servers get the
 * public half, see {@link TrustedKeys}: whoever breaks into one can read settings, but not write
 * any that another server would believe.
 *
 * @author Animesh Kumar Dubey
 */
public final class SigningKey {

    private final PrivateKey secret;
    private final PublicKey open;

    private SigningKey(PrivateKey secret, PublicKey open) {
        this.secret = secret;
        this.open = open;
    }

    /** @return a new random key pair */
    public static SigningKey generate() {
        KeyPair pair = Hashing.sure(() -> KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
        return new SigningKey(pair.getPrivate(), pair.getPublic());
    }

    /**
     * Reads a key pair from the text that {@link #toText} wrote.
     *
     * @param text the secret and the public half in base64, with a colon between them
     * @return the key pair
     */
    public static SigningKey parse(String text) {
        String[] halves = text.split(":", 2);
        return Hashing.sure(() -> {
            KeyFactory factory = KeyFactory.getInstance("Ed25519");
            return new SigningKey(
                    factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(halves[0]))),
                    factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(halves[1]))));
        });
    }

    /** @return the key pair as text. It is a secret. */
    public String toText() {
        Base64.Encoder base64 = Base64.getEncoder();
        return base64.encodeToString(secret.getEncoded()) + ":" + base64.encodeToString(open.getEncoded());
    }

    /** @return the half that everybody may know */
    public PublicKey publicKey() {
        return open;
    }

    byte[] sign(byte[] digest) {
        return Hashing.sure(() -> {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(secret);
            s.update(digest);
            return s.sign();
        });
    }
}
