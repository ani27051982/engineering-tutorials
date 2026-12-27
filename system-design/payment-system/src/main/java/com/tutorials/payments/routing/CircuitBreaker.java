package com.tutorials.payments.routing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A count-based circuit breaker per provider.
 *
 * <ul>
 *   <li><b>CLOSED</b>: calls go through; the last {@code window} outcomes are kept. When at
 *       least {@code minCalls} are known and the failure share reaches
 *       {@code failureThreshold}, it opens.</li>
 *   <li><b>OPEN</b>: calls are refused at once (the router sends the payment to another
 *       provider instead of waiting 10 s for a timeout) until {@code openFor} has passed.</li>
 *   <li><b>HALF_OPEN</b>: up to {@code probes} trial calls go through. All succeed: CLOSED
 *       with a clean window. Any fails: OPEN again.</li>
 * </ul>
 * A failure is a timeout or a refusal (503); a declined card is a healthy answer. Time
 * comes from the caller, so the breaker runs on a virtual clock in the simulation.
 *
 * <p>Every state change starts a new {@link #generation}, and an outcome counts only in the
 * generation its call started in. A timeout takes as long to arrive as the breaker stays
 * open, so without that check the late answers of calls sent <em>before</em> it opened would
 * be taken for the trial calls: three late successes would close it, one late timeout would
 * open it again, whatever the provider is like now.
 *
 * @author Animesh Kumar Dubey
 */
public final class CircuitBreaker {

    /** Breaker state; {@link #ordinal()} is the value of the {@code psp_circuit_state} gauge. */
    public enum State {
        /** Calls flow. */
        CLOSED,
        /** Trial calls only. */
        HALF_OPEN,
        /** Calls refused. */
        OPEN
    }

    /**
     * One state change.
     *
     * @param at     when
     * @param from   old state
     * @param to     new state
     * @param reason why
     */
    public record Transition(Instant at, State from, State to, String reason) {
    }

    private final int window;
    private final int minCalls;
    private final double failureThreshold;
    private final Duration openFor;
    private final int probes;
    private final boolean[] outcomes;
    private int recorded;
    private int failures;
    private State state = State.CLOSED;
    private Instant openedAt;
    private int probesStarted;
    private int probesSucceeded;
    private long opens;
    private long generation;
    private final List<Transition> transitions = new ArrayList<>();

    /**
     * @param window           outcomes remembered while closed
     * @param minCalls         outcomes needed before it may open
     * @param failureThreshold failure share that opens it, for example 0.5
     * @param openFor          how long it stays open
     * @param probes           trial calls while half-open
     */
    public CircuitBreaker(int window, int minCalls, double failureThreshold, Duration openFor, int probes) {
        if (window < 1 || minCalls < 1 || minCalls > window || probes < 1) {
            throw new IllegalArgumentException("bad breaker settings");
        }
        this.window = window;
        this.minCalls = minCalls;
        this.failureThreshold = failureThreshold;
        this.openFor = openFor;
        this.probes = probes;
        this.outcomes = new boolean[window];
    }

    /** @return the defaults used by the router: 20 calls, 10 minimum, 50%, 5 s open, 3 probes */
    public static CircuitBreaker standard() {
        return new CircuitBreaker(20, 10, 0.5, Duration.ofSeconds(5), 3);
    }

    /**
     * Asks to make one call now. While half-open this reserves one of the trial calls.
     *
     * @param now current time
     * @return true if the call may go out
     */
    public synchronized boolean tryAcquire(Instant now) {
        if (state == State.OPEN) {
            if (now.isBefore(openedAt.plus(openFor))) {
                return false;
            }
            move(now, State.HALF_OPEN, "open for " + openFor.toMillis() + " ms");
            probesStarted = 0;
            probesSucceeded = 0;
        }
        if (state == State.HALF_OPEN) {
            if (probesStarted >= probes) {
                return false;
            }
            probesStarted++;
        }
        return true;
    }

    /**
     * @param now current time
     * @return true if a call could go out now (does not reserve a trial call)
     */
    public synchronized boolean wouldAllow(Instant now) {
        return switch (state) {
            case CLOSED -> true;
            case OPEN -> !now.isBefore(openedAt.plus(openFor));
            case HALF_OPEN -> probesStarted < probes;
        };
    }

    /** @return the number of state changes so far: keep it with a call {@link #tryAcquire} just allowed */
    public synchronized long generation() {
        return generation;
    }

    /**
     * Records the outcome of a call that {@link #tryAcquire} allowed.
     *
     * @param now       when it finished
     * @param success   true for an answer (succeeded or declined), false for a timeout or refusal
     * @param startedIn {@link #generation} when the call was allowed; an older one is ignored
     */
    public synchronized void record(Instant now, boolean success, long startedIn) {
        if (startedIn != generation) {
            return; // the call started before the last state change: it says nothing about now
        }
        switch (state) {
            case CLOSED -> {
                int slot = recorded % window;
                if (recorded >= window && !outcomes[slot]) {
                    failures--;
                }
                outcomes[slot] = success;
                if (!success) {
                    failures++;
                }
                recorded++;
                int known = Math.min(recorded, window);
                if (known >= minCalls && failures >= failureThreshold * known) {
                    open(now, failures + " of the last " + known + " calls failed");
                }
            }
            case HALF_OPEN -> {
                if (!success) {
                    open(now, "a trial call failed");
                } else if (++probesSucceeded >= probes) {
                    move(now, State.CLOSED, probes + " trial calls succeeded");
                    recorded = 0;
                    failures = 0;
                }
            }
            case OPEN -> {
                // No call starts while open, so there is nothing to record.
            }
        }
    }

    /**
     * Gives back a call that {@link #tryAcquire} allowed and that was never sent.
     *
     * @param startedIn {@link #generation} when it was allowed
     */
    public synchronized void release(long startedIn) {
        if (startedIn == generation && state == State.HALF_OPEN) {
            probesStarted--;
        }
    }

    private void open(Instant now, String reason) {
        move(now, State.OPEN, reason);
        openedAt = now;
        opens++;
    }

    private void move(Instant now, State to, String reason) {
        transitions.add(new Transition(now, state, to, reason));
        state = to;
        generation++;
    }

    /** @return the current state (an OPEN breaker whose time is up still reads OPEN until asked) */
    public synchronized State state() {
        return state;
    }

    /** @return how often it has opened */
    public synchronized long opens() {
        return opens;
    }

    /** @return every state change, oldest first */
    public synchronized List<Transition> transitions() {
        return List.copyOf(transitions);
    }
}
