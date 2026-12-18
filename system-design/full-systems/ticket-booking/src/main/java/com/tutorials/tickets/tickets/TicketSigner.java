// Author: Animesh Kumar Dubey
package com.tutorials.tickets.tickets;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Issues tickets as signed QR payloads that a gate can check with no network.
 *
 * <p>The payload is {@code v1|ticketId|showId|seatId|bookingId|notBefore|notAfter|keyId},
 * signed with Ed25519. The QR code holds {@code base64url(payload) + "." +
 * base64url(signature)} (about 170 characters, a small QR code). The gate holds only the
 * public keys, so a stolen scanner cannot mint tickets (with an HMAC the gate would need
 * the secret). Rotating keys is adding a new key id; gates keep the old public keys until
 * the tickets signed with them have expired.
 *
 * <p>A real deployment keeps the private key in an HSM or a KMS. Here the key pair is
 * derived from a seed so that the worked examples are reproducible.
 *
 * @author Animesh Kumar Dubey
 */
public final class TicketSigner implements TicketIssuer {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final String keyId;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;

    /**
     * @param keyId key id written into every payload
     * @param seed  seed of the key pair (fixed for reproducible examples)
     */
    public TicketSigner(String keyId, long seed) {
        this.keyId = keyId;
        try {
            SecureRandom rnd = SecureRandom.getInstance("SHA1PRNG");
            rnd.setSeed(seed);
            KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
            g.initialize(NamedParameterSpec.ED25519, rnd);
            KeyPair kp = g.generateKeyPair();
            privateKey = kp.getPrivate();
            publicKey = kp.getPublic();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 is not available", e);
        }
    }

    /** @return the key id */
    public String keyId() {
        return keyId;
    }

    /** @return the public key, which gates hold */
    public PublicKey publicKey() {
        return publicKey;
    }

    /**
     * @param ticketId  ticket id
     * @param showId    show
     * @param seatId    seat
     * @param bookingId booking
     * @param notBefore first second the gate admits it (epoch seconds)
     * @param notAfter  last second the gate admits it (epoch seconds)
     * @return the QR text
     */
    @Override
    public String sign(String ticketId, String showId, String seatId, String bookingId, long notBefore,
                       long notAfter) {
        String payload = String.join("|", "v1", ticketId, showId, seatId, bookingId, Long.toString(notBefore),
                Long.toString(notAfter), keyId);
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(privateKey);
            s.update(bytes);
            return B64.encodeToString(bytes) + "." + B64.encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads a payload without checking the signature (for display and logs).
     *
     * @param qr the QR text
     * @return field name to value, or an empty map if it does not parse
     */
    public static Map<String, String> decode(String qr) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            int dot = qr.indexOf('.');
            String payload = new String(Base64.getUrlDecoder().decode(qr.substring(0, dot)), StandardCharsets.UTF_8);
            String[] f = payload.split("\\|", -1);
            if (f.length != 8 || !f[0].equals("v1")) {
                return out;
            }
            String[] names = {"version", "ticketId", "showId", "seatId", "bookingId", "notBefore", "notAfter", "keyId"};
            for (int i = 0; i < names.length; i++) {
                out.put(names[i], f[i]);
            }
        } catch (RuntimeException e) {
            out.clear();
        }
        return out;
    }
}
