// Author: Animesh Kumar Dubey
package com.tutorials.tickets.flash;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A virtual waiting room for one on-sale: everyone who arrives gets a place in line, and
 * the room lets people into seat selection at a controlled rate, in arrival order, with a
 * signed admission token that the hold endpoint requires.
 *
 * <ul>
 *   <li>One place per account: joining again returns the same place, so refreshing or
 *       opening ten tabs does not help.</li>
 *   <li>Admission is paced: at most {@code admitPerSec}, at most {@code maxActive} shoppers
 *       inside at once, and only while the free seats exceed the active shoppers times the
 *       seats each is expected to buy. Nobody is let in to find nothing left.</li>
 *   <li>An admission lasts {@code admissionTtl}; a shopper who leaves or buys frees the
 *       slot at once. A shopper whose admission ran out is told so ({@code EXPIRED}) and
 *       may join again, at the end of the line.</li>
 *   <li>When no seat is free and none is held, everyone still waiting is told it is sold
 *       out. While seats are only held (they may come back) the line waits. Sold out is not
 *       for ever: when a cancelled seat is free again, the line moves on where it stopped.</li>
 * </ul>
 * The token is {@code base64url(showId|userId|expiresAt) + "." + HMAC-SHA256}, so any edge
 * node can check it without asking the room.
 *
 * <p>Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class WaitingRoom {

    /** Settings. */
    public static final class Config {
        /** Admissions per second at most. */
        public double admitPerSec = 500;
        /** Shoppers inside at once at most. */
        public int maxActive = 5_000;
        /** How long an admission lasts. */
        public long admissionTtlMicros = 10 * 60 * 1_000_000L;
        /** Seats an active shopper is expected to take (0 turns the inventory check off). */
        public double seatsPerShopper = 2.5;
        /** People waiting at once at most: the line is kept in memory. */
        public int maxWaiting = 2_000_000;
    }

    /** Where a user stands. */
    public enum State {
        /** In line. */
        WAITING,
        /** Let in; the token is valid. */
        ADMITTED,
        /** Was let in, but the admission has run out: join again for a new place. */
        EXPIRED,
        /** Nothing left, unless somebody cancels: then it is WAITING again, at the same place. */
        SOLD_OUT,
        /** Never joined. */
        UNKNOWN
    }

    /**
     * A user's status.
     *
     * @param state    where they stand
     * @param position place in line (1 is first), 0 when unknown
     * @param ahead    people still waiting ahead of them
     * @param token    admission token when admitted
     * @param etaSec   rough wait at the current admission rate
     */
    public record Status(State state, long position, long ahead, String token, double etaSec) {
    }

    private record Active(String userId, long until) {
    }

    private record Admission(String token, long until) {
    }

    private final String showId;
    private final Config config;
    private final byte[] key;
    private final List<String> line = new ArrayList<>();
    private final Map<String, Integer> position = new HashMap<>();
    private final Map<String, Admission> admissions = new HashMap<>();
    private final Map<String, Long> activeUntil = new HashMap<>();
    private final Deque<Active> activeOrder = new ArrayDeque<>();
    private int next;
    private double credit;
    private long lastTick;
    private boolean soldOut;
    private long admittedTotal;

    /**
     * @param showId the show on sale
     * @param config settings
     * @param key    HMAC key for admission tokens
     * @param now    microseconds
     */
    public WaitingRoom(String showId, Config config, byte[] key, long now) {
        this.showId = showId;
        this.config = config;
        this.key = key.clone();
        this.lastTick = now;
    }

    /** @return the show */
    public String showId() {
        return showId;
    }

    /**
     * Joins the line (once per account; again only after an admission has run out).
     *
     * @param userId account
     * @param now    microseconds
     * @return the place in line, 1 being first, or 0 when the line is full
     */
    public synchronized long join(String userId, long now) {
        Integer p = position.get(userId);
        Admission a = admissions.get(userId);
        boolean ranOut = a != null && a.until <= now;
        if (p != null && !ranOut) {
            return p + 1;
        }
        if (line.size() - next >= config.maxWaiting) {
            return 0;
        }
        admissions.remove(userId);
        position.put(userId, line.size());
        line.add(userId);
        return line.size();
    }

    /**
     * Lets people in. Called every few hundred milliseconds.
     *
     * @param now        microseconds
     * @param freeSeats  seats neither sold nor held
     * @param heldSeats  seats held right now
     * @return people admitted by this call
     */
    public synchronized int tick(long now, int freeSeats, int heldSeats) {
        expire(now);
        credit = Math.min(config.admitPerSec, credit + (now - lastTick) * config.admitPerSec / 1e6);
        lastTick = now;
        soldOut = freeSeats == 0 && heldSeats == 0; // a cancelled booking opens the show again
        int admitted = 0;
        while (!soldOut && next < line.size() && credit >= 1 && activeUntil.size() < config.maxActive
                && (config.seatsPerShopper == 0 || freeSeats > activeUntil.size() * config.seatsPerShopper)) {
            String user = line.get(next++);
            long until = now + config.admissionTtlMicros;
            activeUntil.put(user, until);
            activeOrder.addLast(new Active(user, until));
            admissions.put(user, new Admission(sign(user, until), until));
            credit -= 1;
            admitted++;
            admittedTotal++;
        }
        return admitted;
    }

    private void expire(long now) {
        while (!activeOrder.isEmpty() && activeOrder.peekFirst().until <= now) {
            Active a = activeOrder.pollFirst();
            if (activeUntil.getOrDefault(a.userId, -1L) == a.until) {
                activeUntil.remove(a.userId);
            }
        }
    }

    /**
     * A shopper is done (bought, gave up, or their checkout ended): the slot is free.
     *
     * @param userId account
     */
    public synchronized void finish(String userId) {
        activeUntil.remove(userId);
    }

    /**
     * @param userId account
     * @param now    microseconds
     * @return where the user stands
     */
    public synchronized Status status(String userId, long now) {
        Integer p = position.get(userId);
        if (p == null) {
            return new Status(State.UNKNOWN, 0, 0, null, 0);
        }
        if (p < next) {
            Admission a = admissions.get(userId);
            return a.until <= now ? new Status(State.EXPIRED, p + 1, 0, null, 0)
                    : new Status(State.ADMITTED, p + 1, 0, a.token, 0);
        }
        if (soldOut) {
            return new Status(State.SOLD_OUT, p + 1, 0, null, 0);
        }
        long ahead = p - next;
        return new Status(State.WAITING, p + 1, ahead, null, ahead / Math.max(1e-9, config.admitPerSec));
    }

    /**
     * Checks an admission token (any edge node can, with the key).
     *
     * @param token  the token
     * @param userId the account presenting it
     * @param now    microseconds
     * @return true if it was issued by this room to this user and has not expired
     */
    public boolean verify(String token, String userId, long now) {
        if (token == null) {
            return false;
        }
        int dot = token.indexOf('.');
        if (dot < 0) {
            return false;
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(token.substring(0, dot)), StandardCharsets.UTF_8);
            String[] f = payload.split("\\|", -1);
            if (f.length != 3 || !f[0].equals(showId) || !f[1].equals(userId) || Long.parseLong(f[2]) <= now) {
                return false;
            }
            return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                    sign(userId, Long.parseLong(f[2])).getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String sign(String userId, long until) {
        String payload = showId + "|" + userId + "|" + until;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] sig = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder b = Base64.getUrlEncoder().withoutPadding();
            return b.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "."
                    + b.encodeToString(java.util.Arrays.copyOf(sig, 16));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return true while no seat is free or held */
    public synchronized boolean soldOut() {
        return soldOut;
    }

    /** @return counter name to value */
    public synchronized Map<String, Long> counters() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("joined", (long) line.size());
        m.put("admitted", admittedTotal);
        m.put("waiting", (long) (soldOut ? 0 : line.size() - next));
        m.put("active", (long) activeUntil.size());
        m.put("sold_out", soldOut ? 1L : 0L);
        return m;
    }
}
