package com.tutorials.controlplane.settings;

import com.tutorials.controlplane.support.Hashing;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * The public keys that a server believes. More than one, so that the signing key can be changed:
 * first every server learns the new one, then the publisher signs with it, then the old one goes.
 *
 * @author Animesh Kumar Dubey
 */
public final class TrustedKeys {

    private final Map<String, PublicKey> byId = new HashMap<>();

    /**
     * Creates the set.
     *
     * @param keys the keys to believe
     */
    public TrustedKeys(PublicKey... keys) {
        for (PublicKey key : keys) {
            byId.put(HexFormat.of().formatHex(id(key)), key);
        }
    }

    /** The first eight bytes of the hash of a public key: enough to tell a few keys apart. */
    static byte[] id(PublicKey key) {
        byte[] encoded = key.getEncoded();
        return Arrays.copyOf(Hashing.sha256(encoded, encoded.length), 8);
    }

    boolean verify(String id, byte[] digest, byte[] signature) {
        PublicKey key = byId.get(id);
        if (key == null) {
            return false;
        }
        return Hashing.sure(() -> {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(digest);
            try {
                return s.verify(signature);
            } catch (java.security.SignatureException malformed) {
                return false; // 64 bytes that are no signature at all
            }
        });
    }
}
