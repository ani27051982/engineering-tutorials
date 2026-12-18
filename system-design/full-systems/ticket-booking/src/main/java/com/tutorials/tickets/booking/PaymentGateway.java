// Author: Animesh Kumar Dubey
package com.tutorials.tickets.booking;

import com.tutorials.tickets.core.Hashing;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A fake payment provider with the behaviour that matters for a booking: idempotency keys,
 * declines, and timeouts where the charge may or may not have happened.
 *
 * <p>Like real providers, a charge request carries an idempotency key and the provider
 * remembers the outcome per key: a second request with the same key returns the first
 * outcome and never charges again. That is what makes it safe to retry a charge whose
 * answer was lost. With {@link #honourIdempotencyKeys} off (the bug regression), every
 * request is a new charge.
 *
 * <p>Outcomes are random with fixed rates and a seed, or scripted per key for the worked
 * examples. Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentGateway {

    /** What the caller hears back. */
    public enum Status {
        /** Charged. */
        APPROVED,
        /** Refused by the bank; final. */
        DECLINED,
        /** No answer in time: the charge may or may not exist. */
        TIMEOUT,
        /** (status query only) no charge exists for this key. */
        NOT_FOUND
    }

    /** What the provider does with one request (for scripts). */
    public enum Behavior {
        /** Charge and answer. */
        APPROVE,
        /** Refuse. */
        DECLINE,
        /** Charge, but the answer is lost: the caller sees a timeout. */
        TIMEOUT_AFTER_CHARGE,
        /** The request is lost before charging: the caller sees a timeout. */
        TIMEOUT_BEFORE_CHARGE
    }

    /**
     * An answer.
     *
     * @param status   outcome
     * @param chargeId the charge id when approved
     */
    public record Answer(Status status, String chargeId) {
    }

    private static final class Charge {
        final String key;
        final String chargeId;
        final long amountMinor;
        final boolean approved;
        boolean refunded;

        Charge(String key, String chargeId, long amountMinor, boolean approved) {
            this.key = key;
            this.chargeId = chargeId;
            this.amountMinor = amountMinor;
            this.approved = approved;
        }
    }

    private final Map<String, Charge> byKey = new HashMap<>();
    private final Map<String, Integer> chargesPerKey = new HashMap<>();
    private final Map<String, Deque<Behavior>> scripts = new HashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private final long seed;
    private long chargeSeq;
    private long requests;
    private long approvedCount;
    private long declined;
    private long timeouts;
    private long replays;
    private long refunds;
    private long refundedMinor;
    private long chargedMinor;

    /** Probability that a new charge is declined. */
    public volatile double declineRate;
    /** Probability that a request times out (half after charging, half before). */
    public volatile double timeoutRate;
    /** Replay the first outcome for a repeated key. Off only in the bug regression. */
    public volatile boolean honourIdempotencyKeys = true;

    /** @param seed seed for the random outcomes */
    public PaymentGateway(long seed) {
        this.seed = seed;
    }

    /**
     * Scripts the next outcomes for one key (used before the random rates).
     *
     * @param key       idempotency key
     * @param behaviors outcomes, in order
     */
    public synchronized void script(String key, Behavior... behaviors) {
        scripts.computeIfAbsent(key, k -> new ArrayDeque<>()).addAll(List.of(behaviors));
    }

    /**
     * Charges once per key.
     *
     * @param key         idempotency key (the booking id)
     * @param amountMinor amount in minor units
     * @return the answer
     */
    public synchronized Answer charge(String key, long amountMinor) {
        requests++;
        Charge existing = byKey.get(key);
        if (existing != null && honourIdempotencyKeys) {
            replays++;
            return existing.approved ? new Answer(Status.APPROVED, existing.chargeId) : new Answer(Status.DECLINED, null);
        }
        int attempt = attempts.merge(key, 1, Integer::sum);
        Behavior b = next(key, attempt);
        switch (b) {
            case APPROVE, TIMEOUT_AFTER_CHARGE -> {
                Charge c = new Charge(key, "ch_" + (++chargeSeq), amountMinor, true);
                byKey.put(key, c);
                chargesPerKey.merge(key, 1, Integer::sum);
                approvedCount++;
                chargedMinor += amountMinor;
                if (b == Behavior.TIMEOUT_AFTER_CHARGE) {
                    timeouts++;
                    return new Answer(Status.TIMEOUT, null);
                }
                return new Answer(Status.APPROVED, c.chargeId);
            }
            case DECLINE -> {
                byKey.put(key, new Charge(key, null, amountMinor, false));
                declined++;
                return new Answer(Status.DECLINED, null);
            }
            default -> {
                timeouts++;
                return new Answer(Status.TIMEOUT, null);
            }
        }
    }

    private Behavior next(String key, int attempt) {
        Deque<Behavior> s = scripts.get(key);
        if (s != null && !s.isEmpty()) {
            return s.pollFirst();
        }
        double u = Hashing.unit(seed, key + "#" + attempt);
        if (u < timeoutRate / 2) {
            return Behavior.TIMEOUT_AFTER_CHARGE;
        }
        if (u < timeoutRate) {
            return Behavior.TIMEOUT_BEFORE_CHARGE;
        }
        if (Hashing.unit(seed + 1, key) < declineRate) {
            return Behavior.DECLINE;
        }
        return Behavior.APPROVE;
    }

    /**
     * Asks what happened to a key (providers offer a lookup by idempotency key or by
     * reference); used when retries keep timing out.
     *
     * @param key idempotency key
     * @return APPROVED, DECLINED or NOT_FOUND
     */
    public synchronized Answer status(String key) {
        Charge c = byKey.get(key);
        if (c == null) {
            return new Answer(Status.NOT_FOUND, null);
        }
        return c.approved ? new Answer(Status.APPROVED, c.chargeId) : new Answer(Status.DECLINED, null);
    }

    /**
     * Refunds the charge of a key, once.
     *
     * @param key idempotency key
     * @return true if the key's charge is refunded now or was already; false if there was
     *         no approved charge
     */
    public synchronized boolean refund(String key) {
        Charge c = byKey.get(key);
        if (c == null || !c.approved) {
            return false;
        }
        if (!c.refunded) {
            c.refunded = true;
            refunds++;
            refundedMinor += c.amountMinor;
        }
        return true;
    }

    /**
     * @param key idempotency key
     * @return true if the key has an approved, unrefunded charge
     */
    public synchronized boolean charged(String key) {
        Charge c = byKey.get(key);
        return c != null && c.approved && !c.refunded;
    }

    /**
     * @param key idempotency key
     * @return true if the key's charge was refunded
     */
    public synchronized boolean refunded(String key) {
        Charge c = byKey.get(key);
        return c != null && c.refunded;
    }

    /** @return keys charged more than once (must be empty) */
    public synchronized List<String> chargedTwice() {
        return chargesPerKey.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).sorted()
                .toList();
    }

    /** @return counter name to value */
    public synchronized Map<String, Long> counters() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("requests", requests);
        m.put("approved", approvedCount);
        m.put("declined", declined);
        m.put("timeouts", timeouts);
        m.put("replays", replays);
        m.put("refunds", refunds);
        m.put("charged_minor", chargedMinor);
        m.put("refunded_minor", refundedMinor);
        return m;
    }
}
