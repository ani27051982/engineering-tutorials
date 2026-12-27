package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.ProviderCharge;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Routing of one payment as a small state machine, so the same logic runs synchronously
 * ({@link PspRouter#charge}) and inside the discrete-event load simulation, where a call
 * and its answer happen at different virtual times.
 *
 * <p>The rules:
 * <ol>
 *   <li>try providers in the router's order (cheapest healthy first), skipping any whose
 *       breaker refuses;</li>
 *   <li>an answer (succeeded or declined) ends it: a decline is never sent elsewhere;</li>
 *   <li>a refusal (503) means nothing was processed: try the next provider;</li>
 *   <li>a timeout means the card may have been charged: ask <em>that</em> provider for the
 *       key's status (after a short wait, with back-off). Charged: done. Never processed
 *       (the key is now closed): it is safe to try the next provider. The status query
 *       fails too: the payment is {@code UNKNOWN} and stays pinned to that provider. It is
 *       never blindly retried at another provider, which would charge the card twice.</li>
 * </ol>
 * {@link PspRouter.Policy#BLIND_RETRY_ON_TIMEOUT} breaks rule 4 on purpose, to show the
 * double charges in the load test.
 *
 * @author Animesh Kumar Dubey
 */
public final class RoutingAttempt {

    /** What the driver must do next. */
    public sealed interface Action permits Call, Query, Done {
    }

    /**
     * Send the charge to this provider.
     *
     * @param psp the provider
     */
    public record Call(RoutedPsp psp) implements Action {
    }

    /**
     * Wait, then ask this provider for the key's status.
     *
     * @param psp   the provider that timed out
     * @param after how long to wait first
     */
    public record Query(RoutedPsp psp, Duration after) implements Action {
    }

    /**
     * Finished.
     *
     * @param result the outcome
     */
    public record Done(RoutedCharge result) implements Action {
    }

    private final PspRouter router;
    private final ChargeRequest request;
    private final List<String> trail = new ArrayList<>();
    private List<RoutedPsp> plan;
    private int next;
    private int attempts;
    private int queries;
    private RoutedPsp current;
    private long startedIn;

    RoutingAttempt(PspRouter router, ChargeRequest request) {
        this.router = router;
        this.request = request;
    }

    /** @return the charge being routed */
    public ChargeRequest request() {
        return request;
    }

    /**
     * @param now when routing starts
     * @return the first action
     */
    public Action start(Instant now) {
        plan = router.rank(request.amountMinor(), now);
        return nextCall(now);
    }

    private Action nextCall(Instant now) {
        while (next < plan.size()) {
            RoutedPsp p = plan.get(next++);
            startedIn = router.acquire(p, now);
            if (startedIn < 0) {
                trail.add(p.name() + ": breaker open, skipped");
                continue;
            }
            attempts++;
            current = p;
            return new Call(p);
        }
        String why = attempts == 0 ? "no provider available" : "every provider refused";
        trail.add(why);
        return done(RoutedCharge.Status.FAILED, null, null);
    }

    /** The call this attempt asked for was not made: gives its place at the breaker back. */
    void notSent() {
        router.release(current, startedIn);
    }

    /**
     * @param now     when the answer (or the timeout) arrived
     * @param outcome what the caller observed
     * @return the next action
     */
    public Action onCall(Instant now, PspAttempt outcome) {
        switch (outcome.kind()) {
            case ANSWERED -> {
                router.observe(current, now, true, startedIn);
                ProviderCharge c = outcome.charge();
                trail.add(current.name() + ": " + c.status().name().toLowerCase() + " " + c.chargeId());
                return done(c.status() == ChargeStatus.SUCCEEDED ? RoutedCharge.Status.SUCCEEDED
                        : RoutedCharge.Status.DECLINED, current.name(), c);
            }
            case UNAVAILABLE -> {
                router.observe(current, now, false, startedIn);
                trail.add(current.name() + ": refused (503), nothing charged");
                return nextCall(now);
            }
            default -> {
                router.observe(current, now, false, startedIn);
                if (router.policy() == PspRouter.Policy.BLIND_RETRY_ON_TIMEOUT) {
                    trail.add(current.name() + ": timed out, retried elsewhere without asking (unsafe)");
                    return nextCall(now);
                }
                trail.add(current.name() + ": timed out, outcome unknown");
                return new Query(current, router.statusQueryDelay());
            }
        }
    }

    /**
     * @param now      when the status answer arrived
     * @param found    the charge, when the provider answered and had one
     * @param answered false when the status query itself failed
     * @return the next action
     */
    public Action onQuery(Instant now, Optional<ProviderCharge> found, boolean answered) {
        queries++;
        if (answered) {
            if (found.isPresent()) {
                ProviderCharge c = found.get();
                trail.add(current.name() + ": status query found " + c.status().name().toLowerCase() + " "
                        + c.chargeId());
                return done(c.status() == ChargeStatus.SUCCEEDED ? RoutedCharge.Status.SUCCEEDED
                        : RoutedCharge.Status.DECLINED, current.name(), c);
            }
            trail.add(current.name() + ": status query: never processed, key closed");
            return nextCall(now);
        }
        if (queries < router.maxStatusQueries()) {
            trail.add(current.name() + ": status query failed, asking again");
            return new Query(current, router.statusQueryDelay().multipliedBy(1L << queries));
        }
        trail.add(current.name() + ": status unknown after " + queries + " queries, pinned to " + current.name());
        return done(RoutedCharge.Status.UNKNOWN, current.name(), null);
    }

    private Done done(RoutedCharge.Status status, String psp, ProviderCharge charge) {
        return new Done(new RoutedCharge(status, psp, charge, attempts, queries, List.copyOf(trail)));
    }
}
