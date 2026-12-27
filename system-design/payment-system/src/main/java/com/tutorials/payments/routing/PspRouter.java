package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.support.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Routes charges over several providers by health and cost, with a circuit breaker per
 * provider.
 *
 * <p><b>Order.</b> Providers whose breaker would refuse are left out. The rest are split
 * into healthy (success EWMA at least {@code healthyAbove}) and unhealthy; healthy ones
 * come first, cheapest fee for this amount first; unhealthy ones follow as a last resort,
 * healthiest first. A cheap provider that starts failing therefore loses its traffic in
 * two steps: its health score drops below the line within a few calls, and if it keeps
 * failing its breaker opens and it is skipped without even a call.
 *
 * <p><b>Health.</b> An exponentially weighted moving average of answers (1) versus
 * timeouts and refusals (0), weight {@code alpha} per call. A provider that is ranked last
 * gets no calls, so its score could never improve; the score therefore also heals with
 * time, halving the distance to 1 for every {@code healHalfLife} without calls. After a
 * long quiet spell the cheap provider is tried again, and its first calls decide whether
 * it stays first.
 *
 * <p>The per-payment rules (what to do after a refusal or a timeout) live in
 * {@link RoutingAttempt}.
 *
 * @author Animesh Kumar Dubey
 */
public final class PspRouter {

    /** What to do after a timeout. */
    public enum Policy {
        /** Ask the provider that timed out; fail over only when it says it never processed the key. */
        SAFE,
        /** Retry at the next provider at once (the anti-pattern: charges twice when the first one processed it). */
        BLIND_RETRY_ON_TIMEOUT
    }

    /**
     * Router settings.
     *
     * @param healthyAbove      success EWMA needed to count as healthy, for example 0.8
     * @param alpha             EWMA weight of the newest call, for example 0.1
     * @param statusQueryDelay  wait before the first status query after a timeout
     * @param maxStatusQueries  status queries before giving up as UNKNOWN
     * @param healHalfLife      without calls, the distance of the score to 1 halves this often
     * @param breakers          false turns circuit breaking off (load-test comparison)
     * @param policy            timeout policy
     */
    public record Settings(double healthyAbove, double alpha, Duration statusQueryDelay, int maxStatusQueries,
                           Duration healHalfLife, boolean breakers, Policy policy) {

        /**
         * @return 0.8 healthy line, alpha 0.1, status queries after 500 ms, 1 s, 2 s, healing
         *         half-life 2 s, breakers on, safe policy
         */
        public static Settings standard() {
            return new Settings(0.8, 0.1, Duration.ofMillis(500), 3, Duration.ofSeconds(2), true, Policy.SAFE);
        }

        /**
         * @param on whether breakers are on
         * @return a copy
         */
        public Settings withBreakers(boolean on) {
            return new Settings(healthyAbove, alpha, statusQueryDelay, maxStatusQueries, healHalfLife, on, policy);
        }

        /**
         * @param p the timeout policy
         * @return a copy
         */
        public Settings withPolicy(Policy p) {
            return new Settings(healthyAbove, alpha, statusQueryDelay, maxStatusQueries, healHalfLife, breakers, p);
        }
    }

    private final List<RoutedPsp> psps;
    private final Settings settings;
    private final Map<String, CircuitBreaker> breakers = new LinkedHashMap<>();
    private final Map<String, Double> health = new LinkedHashMap<>();
    private final Map<String, long[]> outcomes = new LinkedHashMap<>();
    private final Map<String, Instant> lastCall = new LinkedHashMap<>();

    /**
     * @param psps     the providers, in a fixed order (ties in fee keep it)
     * @param settings settings
     */
    public PspRouter(List<? extends RoutedPsp> psps, Settings settings) {
        this.psps = List.copyOf(psps);
        this.settings = settings;
        for (RoutedPsp p : psps) {
            breakers.put(p.name(), CircuitBreaker.standard());
            health.put(p.name(), 1.0);
            outcomes.put(p.name(), new long[2]);
        }
    }

    /** @return the timeout policy */
    public Policy policy() {
        return settings.policy();
    }

    Duration statusQueryDelay() {
        return settings.statusQueryDelay();
    }

    int maxStatusQueries() {
        return settings.maxStatusQueries();
    }

    /**
     * The order to try providers in for this amount, now.
     *
     * @param amountMinor charge amount
     * @param now         current time
     * @return providers to try, best first
     */
    public synchronized List<RoutedPsp> rank(long amountMinor, Instant now) {
        List<RoutedPsp> healthy = new ArrayList<>();
        List<RoutedPsp> sick = new ArrayList<>();
        for (RoutedPsp p : psps) {
            if (settings.breakers() && !breakers.get(p.name()).wouldAllow(now)) {
                continue;
            }
            (health(p.name(), now) >= settings.healthyAbove() ? healthy : sick).add(p);
        }
        healthy.sort(Comparator.comparingLong(p -> p.feeFor(amountMinor)));
        sick.sort(Comparator.comparingDouble((RoutedPsp p) -> health(p.name(), now)).reversed());
        healthy.addAll(sick);
        return healthy;
    }

    /** @return the breaker generation the call starts in, or -1 when the breaker refuses it */
    synchronized long acquire(RoutedPsp p, Instant now) {
        CircuitBreaker b = breakers.get(p.name());
        return settings.breakers() && !b.tryAcquire(now) ? -1 : b.generation();
    }

    synchronized void release(RoutedPsp p, long startedIn) {
        breakers.get(p.name()).release(startedIn);
    }

    synchronized void observe(RoutedPsp p, Instant now, boolean success, long startedIn) {
        if (settings.breakers()) {
            breakers.get(p.name()).record(now, success, startedIn);
        }
        double h = health(p.name(), now);
        health.put(p.name(), h + settings.alpha() * ((success ? 1.0 : 0.0) - h));
        lastCall.put(p.name(), now);
        outcomes.get(p.name())[success ? 0 : 1]++;
    }

    /**
     * Starts routing one charge; drive it with the returned attempt's methods.
     *
     * @param request the charge (its idempotency key is the payment id)
     * @return the attempt
     */
    public RoutingAttempt begin(ChargeRequest request) {
        return new RoutingAttempt(this, request);
    }

    /**
     * Routes one charge synchronously: calls, waits and status queries happen in this
     * thread, and waits go through {@code sleeper} ({@code clock::advance} in tests).
     *
     * @param request the charge
     * @param clock   the clock
     * @param sleeper spends the latency and the waits
     * @return the outcome
     */
    public RoutedCharge charge(ChargeRequest request, Clock clock, Sleeper sleeper) {
        return charge(request, clock, sleeper, psp -> { });
    }

    /**
     * As {@link #charge(ChargeRequest, Clock, Sleeper)}, telling the caller which provider is
     * next <em>before</em> anything is sent there, so that it can write the name down: after a
     * crash that is the provider to ask.
     *
     * @param request    the charge
     * @param clock      the clock
     * @param sleeper    spends the latency and the waits
     * @param beforeCall gets the provider's name before each call; when it throws, that call is
     *                   not made and the exception goes to the caller
     * @return the outcome
     */
    public RoutedCharge charge(ChargeRequest request, Clock clock, Sleeper sleeper, Consumer<String> beforeCall) {
        RoutingAttempt attempt = begin(request);
        RoutingAttempt.Action a = attempt.start(clock.instant());
        while (true) {
            switch (a) {
                case RoutingAttempt.Done d -> {
                    return d.result();
                }
                case RoutingAttempt.Call c -> {
                    try {
                        beforeCall.accept(c.psp().name());
                    } catch (RuntimeException stopped) {
                        attempt.notSent();
                        throw stopped;
                    }
                    PspAttempt r;
                    try {
                        r = c.psp().attempt(request, clock.instant());
                    } catch (RuntimeException broken) {
                        // A reset connection, an unreadable answer: as open as a timeout, so ask.
                        r = new PspAttempt(PspAttempt.Kind.TIMED_OUT, null, 0);
                    }
                    sleeper.sleep(Duration.ofNanos(r.latencyMicros() * 1000));
                    a = attempt.onCall(clock.instant(), r);
                }
                case RoutingAttempt.Query q -> {
                    sleeper.sleep(q.after());
                    a = query(attempt, q.psp(), request.idempotencyKey(), clock.instant());
                }
            }
        }
    }

    /**
     * Runs one status query for an attempt and feeds the answer back to it.
     *
     * @param attempt the attempt that asked
     * @param psp     the provider
     * @param key     the idempotency key
     * @param now     current time
     * @return the attempt's next action
     */
    public static RoutingAttempt.Action query(RoutingAttempt attempt, RoutedPsp psp, String key, Instant now) {
        Optional<ProviderCharge> found;
        try {
            found = psp.statusOf(key, now);
        } catch (RuntimeException down) { // whatever went wrong, it was no answer
            return attempt.onQuery(now, Optional.empty(), false);
        }
        return attempt.onQuery(now, found, true);
    }

    /**
     * Asks the provider an UNKNOWN payment is pinned to what happened (the sweeper's job).
     *
     * @param psp the provider's name
     * @param key the payment's idempotency key
     * @param now current time
     * @return the charge; empty if never processed (the key is now closed); or throws
     * @throws ProviderUnavailableException if the status API still cannot answer
     */
    public Optional<ProviderCharge> statusOf(String psp, String key, Instant now) {
        return provider(psp).statusOf(key, now);
    }

    /**
     * @param name a provider name
     * @return the provider
     */
    public RoutedPsp provider(String name) {
        return psps.stream().filter(p -> p.name().equals(name)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no provider " + name));
    }

    /** @return the providers in their fixed order */
    public List<RoutedPsp> providers() {
        return psps;
    }

    /**
     * @param psp a provider name
     * @return its breaker
     */
    public synchronized CircuitBreaker breaker(String psp) {
        return breakers.get(psp);
    }

    /**
     * @param psp a provider name
     * @return its success EWMA, 0 to 1
     */
    public synchronized double health(String psp) {
        return health.get(psp);
    }

    /**
     * @param psp a provider name
     * @param now current time
     * @return its success score now, healed for the time since its last call
     */
    public synchronized double health(String psp, Instant now) {
        double h = health.get(psp);
        Instant last = lastCall.get(psp);
        if (last == null || !now.isAfter(last) || h >= 1.0) {
            return h;
        }
        double halfLives = Duration.between(last, now).toNanos() / (double) settings.healHalfLife().toNanos();
        return 1 - (1 - h) * StrictMath.pow(0.5, halfLives);
    }

    /**
     * @param psp a provider name
     * @return {answered, failed} call counts
     */
    public synchronized long[] outcomes(String psp) {
        return outcomes.get(psp).clone();
    }
}
