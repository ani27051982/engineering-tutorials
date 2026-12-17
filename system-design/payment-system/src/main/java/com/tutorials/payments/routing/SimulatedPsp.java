package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.reconciliation.SettlementLine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * A provider whose behaviour is a seeded random model that can change over time (a
 * degradation window), for routing tests and the load simulation.
 *
 * <p>Like a real PSP it deduplicates on the idempotency key: a repeated key returns the
 * original charge and never charges twice. What it cannot do is know about other
 * providers: the same key sent to two providers is two charges. That is the double charge
 * the router must never cause.
 *
 * <p>Processing is instantaneous at the start of the call; only the answer takes time. A
 * "slow" call is processed but answered after the caller's timeout, so the caller sees a
 * timeout for a card that was charged; a "blackhole" call is lost before processing.
 * {@link #statusOf} answers authoritatively and closes an unknown key, so a late copy of a
 * lost request is refused (see {@link RoutedPsp#statusOf}).
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedPsp implements RoutedPsp {

    /** Scripted outcome for the next call, overriding the model (tests). */
    public enum Scripted {
        /** Succeeds at once. */
        OK,
        /** Declined at once. */
        DECLINE,
        /** 503 before processing. */
        UNAVAILABLE,
        /** Lost before processing; the caller times out. */
        BLACKHOLE,
        /** Processed, answer lost; the caller times out. */
        SLOW
    }

    private record Window(Instant from, Instant to, PspProfile profile) {
    }

    private final String name;
    private final long feeBasisPoints;
    private final long feeFixedMinor;
    private final long timeoutMicros;
    private final PspProfile baseline;
    private final List<Window> windows = new ArrayList<>();
    private final SplittableRandom random;
    private final Deque<Scripted> script = new ArrayDeque<>();
    private final Deque<Boolean> statusScript = new ArrayDeque<>();
    private final Map<String, ProviderCharge> byKey = new LinkedHashMap<>();
    private final Map<String, ProviderCharge> byId = new LinkedHashMap<>();
    private final Map<String, ProviderRefund> refundsByKey = new LinkedHashMap<>();
    private final Set<String> closed = new HashSet<>();
    private long calls;
    private long statusQueries;

    /**
     * @param name           short name; charge ids are {@code <name>_ch_<n>}
     * @param feeBasisPoints percentage fee in hundredths of a percent
     * @param feeFixedMinor  fixed fee per charge
     * @param clientTimeout  how long the caller waits for an answer
     * @param baseline       behaviour outside any degradation window
     * @param seed           random seed (same seed, same calls: same outcomes)
     */
    public SimulatedPsp(String name, long feeBasisPoints, long feeFixedMinor, Duration clientTimeout,
                        PspProfile baseline, long seed) {
        this.name = name;
        this.feeBasisPoints = feeBasisPoints;
        this.feeFixedMinor = feeFixedMinor;
        this.timeoutMicros = clientTimeout.toNanos() / 1000;
        this.baseline = baseline;
        this.random = new SplittableRandom(seed);
    }

    /**
     * Uses {@code profile} instead of the baseline for calls in {@code [from, to)}.
     *
     * @param from    start
     * @param to      end (exclusive)
     * @param profile behaviour during the window
     * @return this
     */
    public synchronized SimulatedPsp degrade(Instant from, Instant to, PspProfile profile) {
        windows.add(new Window(from, to, profile));
        return this;
    }

    /**
     * Forces the outcome of the next calls, ahead of the model.
     *
     * @param outcomes in call order
     * @return this
     */
    public synchronized SimulatedPsp script(Scripted... outcomes) {
        script.addAll(List.of(outcomes));
        return this;
    }

    /**
     * Forces whether the next status queries can be answered (true) or fail (false).
     *
     * @param available in query order
     * @return this
     */
    public synchronized SimulatedPsp scriptStatus(Boolean... available) {
        statusScript.addAll(List.of(available));
        return this;
    }

    /**
     * @param now an instant
     * @return the profile in force then
     */
    public synchronized PspProfile profileAt(Instant now) {
        for (Window w : windows) {
            if (!now.isBefore(w.from()) && now.isBefore(w.to())) {
                return w.profile();
            }
        }
        return baseline;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public long feeFor(long amountMinor) {
        return (amountMinor * feeBasisPoints + 5_000) / 10_000 + feeFixedMinor;
    }

    @Override
    public synchronized PspAttempt attempt(ChargeRequest request, Instant now) {
        calls++;
        PspProfile p = profileAt(now);
        Scripted outcome = script.isEmpty() ? sample(p) : script.removeFirst();
        long latency = latency(p);
        if (outcome == Scripted.UNAVAILABLE || closed.contains(request.idempotencyKey())) {
            return new PspAttempt(PspAttempt.Kind.UNAVAILABLE, null, Math.min(latency / 10 + 1_000, timeoutMicros));
        }
        if (outcome == Scripted.BLACKHOLE) {
            return new PspAttempt(PspAttempt.Kind.TIMED_OUT, null, timeoutMicros);
        }
        ProviderCharge charge = byKey.get(request.idempotencyKey());
        if (charge == null) {
            boolean declined = outcome == Scripted.DECLINE;
            charge = new ProviderCharge(name + "_ch_" + (byId.size() + 1), request.idempotencyKey(),
                    declined ? ChargeStatus.DECLINED : ChargeStatus.SUCCEEDED, request.amountMinor(),
                    request.currency(), declined ? "card_declined" : null, now);
            byKey.put(request.idempotencyKey(), charge);
            byId.put(charge.chargeId(), charge);
        }
        if (outcome == Scripted.SLOW || latency >= timeoutMicros) {
            return new PspAttempt(PspAttempt.Kind.TIMED_OUT, null, timeoutMicros);
        }
        return new PspAttempt(PspAttempt.Kind.ANSWERED, charge, latency);
    }

    private Scripted sample(PspProfile p) {
        double u = random.nextDouble();
        if ((u -= p.unavailableRate()) < 0) {
            return Scripted.UNAVAILABLE;
        }
        if ((u -= p.blackholeRate()) < 0) {
            return Scripted.BLACKHOLE;
        }
        if ((u -= p.slowRate()) < 0) {
            return Scripted.SLOW;
        }
        if ((u -= p.declineRate()) < 0) {
            return Scripted.DECLINE;
        }
        return Scripted.OK;
    }

    private long latency(PspProfile p) {
        double g = gaussian();
        return Math.max(1, Math.round(p.medianLatencyMicros() * StrictMath.exp(p.latencySigma() * g)));
    }

    private double gaussian() {
        // Box-Muller from the seeded stream (SplittableRandom has no nextGaussian in every JDK).
        double u1 = Math.max(random.nextDouble(), 1e-12);
        double u2 = random.nextDouble();
        return StrictMath.sqrt(-2 * StrictMath.log(u1)) * StrictMath.cos(2 * Math.PI * u2);
    }

    @Override
    public synchronized Optional<ProviderCharge> statusOf(String idempotencyKey, Instant now) {
        statusQueries++;
        boolean available = statusScript.isEmpty()
                ? random.nextDouble() >= profileAt(now).statusUnavailableRate() : statusScript.removeFirst();
        if (!available) {
            throw new ProviderUnavailableException(name + " status API returned 503");
        }
        ProviderCharge c = byKey.get(idempotencyKey);
        if (c == null) {
            closed.add(idempotencyKey); // a late copy of the lost request is now refused
        }
        return Optional.ofNullable(c);
    }

    @Override
    public synchronized ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor, Instant now) {
        ProviderRefund existing = refundsByKey.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        ProviderCharge charge = byId.get(chargeId);
        if (charge == null || charge.status() != ChargeStatus.SUCCEEDED) {
            throw new IllegalArgumentException("no successful charge " + chargeId + " at " + name);
        }
        long already = refundsByKey.values().stream().filter(r -> r.chargeId().equals(chargeId))
                .mapToLong(ProviderRefund::amountMinor).sum();
        if (amountMinor <= 0 || already + amountMinor > charge.amountMinor()) {
            throw new IllegalArgumentException("refund exceeds the charge");
        }
        ProviderRefund refund = new ProviderRefund(name + "_re_" + (refundsByKey.size() + 1), chargeId, amountMinor,
                charge.currency(), now);
        refundsByKey.put(idempotencyKey, refund);
        return refund;
    }

    /**
     * @param idempotencyKey our key
     * @return the charge this provider holds for the key, if any (an outside view for tests
     *         and the simulation; production code asks through {@link #statusOf})
     */
    public synchronized Optional<ProviderCharge> chargeFor(String idempotencyKey) {
        return Optional.ofNullable(byKey.get(idempotencyKey));
    }

    /** @return keys of every successful charge, in charge order */
    public synchronized List<String> chargedKeys() {
        List<String> out = new ArrayList<>();
        for (ProviderCharge c : byId.values()) {
            if (c.status() == ChargeStatus.SUCCEEDED) {
                out.add(c.idempotencyKey());
            }
        }
        return out;
    }

    /** @return the settlement report: successful charges and refunds, with fees */
    public synchronized List<SettlementLine> settlementReport() {
        List<SettlementLine> lines = new ArrayList<>();
        for (ProviderCharge c : byId.values()) {
            if (c.status() == ChargeStatus.SUCCEEDED) {
                lines.add(new SettlementLine(c.chargeId(), c.idempotencyKey(), SettlementLine.Type.CHARGE,
                        c.amountMinor(), feeFor(c.amountMinor()), c.currency()));
            }
        }
        for (ProviderRefund r : refundsByKey.values()) {
            lines.add(new SettlementLine(r.refundId(), byId.get(r.chargeId()).idempotencyKey(),
                    SettlementLine.Type.REFUND, r.amountMinor(), 0, r.currency()));
        }
        return lines;
    }

    /** @return charge calls received */
    public synchronized long calls() {
        return calls;
    }

    /** @return status queries received */
    public synchronized long statusQueries() {
        return statusQueries;
    }

    /** @return successful charges */
    public synchronized long successfulCharges() {
        return byId.values().stream().filter(c -> c.status() == ChargeStatus.SUCCEEDED).count();
    }
}
