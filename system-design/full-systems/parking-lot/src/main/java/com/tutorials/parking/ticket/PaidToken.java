package com.tutorials.parking.ticket;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A "paid until" proof printed on the ticket (as a barcode) by the pay station: an HMAC of the
 * ticket id and the time it is paid until, under a key the site's gates share. An exit gate
 * that has lost its network can still verify it locally and open for a paid ticket, without
 * trusting anything the driver could forge.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaidToken {

    private final byte[] key;

    /**
     * @param secret site key shared by pay stations and gates
     */
    public PaidToken(String secret) {
        this.key = secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @param ticketId        ticket
     * @param paidUntilMillis the driver may exit until then without paying more
     * @return token {@code paidUntil.signature}
     */
    public String sign(String ticketId, long paidUntilMillis) {
        return paidUntilMillis + "." + mac(ticketId + "|" + paidUntilMillis);
    }

    /**
     * @param ticketId  ticket
     * @param token     token read from the ticket
     * @param nowMillis now (gate clock)
     * @return true if the token is genuine for this ticket and not expired
     */
    public boolean valid(String ticketId, String token, long nowMillis) {
        if (token == null) {
            return false;
        }
        int dot = token.indexOf('.');
        if (dot <= 0) {
            return false;
        }
        long until;
        try {
            until = Long.parseLong(token.substring(0, dot));
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = mac(ticketId + "|" + until);
        boolean same = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                token.substring(dot + 1).getBytes(StandardCharsets.UTF_8));
        return same && nowMillis <= until;
    }

    private String mac(String data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] d = m.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                b.append(String.format("%02x", d[i]));
            }
            return b.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
