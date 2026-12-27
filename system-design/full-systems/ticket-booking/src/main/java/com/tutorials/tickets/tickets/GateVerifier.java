// Author: Animesh Kumar Dubey
package com.tutorials.tickets.tickets;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A gate scanner that works offline: it checks a ticket's signature with the public keys
 * it was loaded with, that the ticket is for this show and inside its time window, that
 * this device has not admitted it already, and that it is not on the last revocation list
 * the device synced.
 *
 * <p>What offline cannot do: two gates that are both offline can each admit the same
 * ticket once (a screenshot shared with a friend), and a ticket refunded after the last
 * sync is still admitted. {@link #sync} closes both gaps when the network is back: it
 * merges the other gates' scan logs and the revocations, and reports duplicates it finds.
 * Venues sync every few seconds when the network is up, so the gap is small in practice.
 *
 * <p>The seat of a refunded ticket may have been sold again. The new ticket has an id of its
 * own, so every gate admits it, whatever it has scanned or synced before. Somebody who went in
 * with the old ticket before the gate heard of the refund is on the list
 * {@link #admittedThenRevoked}, and at a synced gate the old ticket reads {@code REVOKED}.
 *
 * <p>Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class GateVerifier {

    /** The gate's answer. */
    public enum Verdict {
        /** Open the gate. */
        ADMIT,
        /** Not a ticket of this platform. */
        MALFORMED,
        /** Signed with a key this gate does not know. */
        UNKNOWN_KEY,
        /** The signature does not match (edited or forged). */
        BAD_SIGNATURE,
        /** A ticket for another show. */
        WRONG_SHOW,
        /** Before the admission window. */
        TOO_EARLY,
        /** After the admission window. */
        TOO_LATE,
        /** This ticket already went through a gate this device knows about. */
        ALREADY_SCANNED,
        /** Refunded or cancelled. */
        REVOKED
    }

    private final String gateId;
    private final String showId;
    private final Map<String, PublicKey> keys;
    private final Set<String> scanned = new HashSet<>();
    private final Set<String> revoked = new HashSet<>();
    private final List<String> log = new ArrayList<>();

    /**
     * @param gateId device id
     * @param showId the show this gate admits to
     * @param keys   key id to public key
     */
    public GateVerifier(String gateId, String showId, Map<String, PublicKey> keys) {
        this.gateId = gateId;
        this.showId = showId;
        this.keys = new LinkedHashMap<>(keys);
    }

    /** @return device id */
    public String gateId() {
        return gateId;
    }

    /**
     * Checks one ticket.
     *
     * @param qr     the scanned text
     * @param nowSec epoch seconds on the device
     * @return the verdict
     */
    public synchronized Verdict scan(String qr, long nowSec) {
        Verdict v = check(qr, nowSec);
        if (v == Verdict.ADMIT) {
            scanned.add(TicketSigner.decode(qr).get("ticketId"));
            log.add(TicketSigner.decode(qr).get("ticketId"));
        }
        return v;
    }

    private Verdict check(String qr, long nowSec) {
        if (qr == null || qr.indexOf('.') < 0) {
            return Verdict.MALFORMED;
        }
        Map<String, String> f = TicketSigner.decode(qr);
        if (f.isEmpty()) {
            return Verdict.MALFORMED;
        }
        PublicKey key = keys.get(f.get("keyId"));
        if (key == null) {
            return Verdict.UNKNOWN_KEY;
        }
        try {
            int dot = qr.indexOf('.');
            byte[] payload = Base64.getUrlDecoder().decode(qr.substring(0, dot));
            byte[] sig = Base64.getUrlDecoder().decode(qr.substring(dot + 1));
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(payload);
            if (!s.verify(sig) || !new String(payload, StandardCharsets.UTF_8).contains("|")) {
                return Verdict.BAD_SIGNATURE;
            }
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return Verdict.BAD_SIGNATURE;
        }
        if (!showId.equals(f.get("showId"))) {
            return Verdict.WRONG_SHOW;
        }
        if (nowSec < Long.parseLong(f.get("notBefore"))) {
            return Verdict.TOO_EARLY;
        }
        if (nowSec > Long.parseLong(f.get("notAfter"))) {
            return Verdict.TOO_LATE;
        }
        String ticketId = f.get("ticketId");
        if (revoked.contains(ticketId)) {
            return Verdict.REVOKED;
        }
        if (scanned.contains(ticketId)) {
            return Verdict.ALREADY_SCANNED;
        }
        return Verdict.ADMIT;
    }

    /**
     * Back online: learn revocations and what the other gates admitted.
     *
     * @param revokedTicketIds tickets refunded or cancelled
     * @param otherGateScans   tickets other gates admitted
     * @return tickets this gate admitted that another gate had admitted too (duplicates
     *         that got in while both were offline)
     */
    public synchronized List<String> sync(Collection<String> revokedTicketIds, Collection<String> otherGateScans) {
        revoked.addAll(revokedTicketIds);
        List<String> duplicates = new ArrayList<>();
        for (String t : otherGateScans) {
            if (log.contains(t) && !duplicates.contains(t)) {
                duplicates.add(t);
            }
            scanned.add(t);
        }
        return duplicates;
    }

    /** @return tickets this device admitted that are revoked: their holders are inside without a seat */
    public synchronized List<String> admittedThenRevoked() {
        return log.stream().filter(revoked::contains).toList();
    }

    /** @return tickets this device admitted, in order */
    public synchronized List<String> scanLog() {
        return List.copyOf(log);
    }
}
