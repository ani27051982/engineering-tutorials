package com.tutorials.saga.core;

import java.util.EnumMap;
import java.util.Map;

/**
 * Every knob of the saga system in one place: cluster shape, timeouts, faults and the
 * switches that turn each safety mechanism off (used only by the regression tests and the
 * anti-pattern row of the load test, to show what each mechanism prevents).
 *
 * <p>A plain mutable class rather than a record because scenarios start from
 * {@link #defaults()} and change a few fields; {@link #copy()} gives an independent copy.
 * Times are microseconds.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaConfig {

    // ---- cluster --------------------------------------------------------------------
    /** Seed of every random choice (bus faults, jitter, service times). */
    public long seed = 1;
    /** Saga partitions; a saga belongs to {@code partition(orderId)}. */
    public int partitions = 16;
    /** Orchestrator instances sharing the partitions. */
    public int instances = 4;
    /** Lease time to live; instances renew every third of it. */
    public long leaseTtl = 2_000_000;

    // ---- steps ----------------------------------------------------------------------
    /** Back-off between attempts of a step. */
    public RetryPolicy retry = RetryPolicy.DEFAULT;
    /** How long the orchestrator waits for a reply before it counts a timeout, per step. */
    public final Map<Step, Long> stepTimeout = new EnumMap<>(Map.of(
            Step.RESERVE, 300_000L, Step.CHARGE, 1_000_000L, Step.SHIP, 600_000L,
            Step.COMMIT, 300_000L, Step.RELEASE, 300_000L));
    /** Attempts at the reservation before the saga gives up and compensates. */
    public int maxReserveAttempts = 5;
    /** How often each instance runs the stuck-saga sweeper (the choreography tracker checks at each re-publish). */
    public long sweepInterval = 5_000_000;
    /** A step that has not finished after this long is flagged as stuck (and alerted on). */
    public long stuckAfter = 30_000_000;

    // ---- safety switches (all on in production; off only to show the bug) -------------
    /** Participants remember processed message ids and replay the first answer. */
    public boolean dedupe = true;
    /** The saga log refuses writes carrying an older fencing token. */
    public boolean fencing = true;
    /** Saga state is in a durable log; off means it lived only in the orchestrator's memory. */
    public boolean durableLog = true;
    /** A release that finds no reservation leaves a tombstone, so a late reserve is refused. */
    public boolean tombstones = true;
    /** A retry resends the same command id (off: a new id per attempt, which defeats dedupe). */
    public boolean reuseCommandId = true;
    /** A cancel during a PENDING saga is recorded and honoured before the pivot (off: applied at once). */
    public boolean semanticLock = true;

    // ---- message bus ----------------------------------------------------------------
    /** Probability that one delivery is lost. */
    public double drop;
    /** Probability that one delivery arrives twice. */
    public double duplicate;
    /** Smallest delivery delay. */
    public long minDelay = 300;
    /** Median of the log-normal part of the delay. */
    public long medianDelay = 1_000;
    /** Spread of the log-normal part (0: fixed delay, so no reordering). */
    public double delaySigma = 0.8;
    /** Largest delivery delay. */
    public long maxDelay = 250_000;

    // ---- participants ---------------------------------------------------------------
    /** Probability that inventory answers "unavailable, try again". */
    public double inventoryTransient;
    /** Probability that payment answers "unavailable, try again". */
    public double paymentTransient;
    /** Probability that shipping answers "unavailable, try again". */
    public double shippingTransient;
    /** Share of cards declined (decided per saga, so a retry gets the same answer). */
    public double declineRate;
    /** Shipping is down (every call unavailable) from this time... */
    public long shippingOutageFrom = -1;
    /** ...to this time. */
    public long shippingOutageTo = -1;
    /** Median service time of inventory. */
    public long inventoryService = 1_000;
    /** Median service time of payment. */
    public long paymentService = 30_000;
    /** Median service time of shipping. */
    public long shippingService = 10_000;
    /** Spread of the log-normal service times (0: fixed). */
    public double serviceSigma = 0.5;

    // ---- output ---------------------------------------------------------------------
    /** Keep a human-readable history per saga (off in the large simulation to save memory). */
    public boolean trace = true;

    /** @return the defaults: 16 partitions, 4 instances, a 2 s lease, a quiet bus */
    public static SagaConfig defaults() {
        return new SagaConfig();
    }

    /** @return an independent copy */
    public SagaConfig copy() {
        SagaConfig c = new SagaConfig();
        c.seed = seed;
        c.partitions = partitions;
        c.instances = instances;
        c.leaseTtl = leaseTtl;
        c.retry = retry;
        c.stepTimeout.putAll(stepTimeout);
        c.maxReserveAttempts = maxReserveAttempts;
        c.sweepInterval = sweepInterval;
        c.stuckAfter = stuckAfter;
        c.dedupe = dedupe;
        c.fencing = fencing;
        c.durableLog = durableLog;
        c.tombstones = tombstones;
        c.reuseCommandId = reuseCommandId;
        c.semanticLock = semanticLock;
        c.drop = drop;
        c.duplicate = duplicate;
        c.minDelay = minDelay;
        c.medianDelay = medianDelay;
        c.delaySigma = delaySigma;
        c.maxDelay = maxDelay;
        c.inventoryTransient = inventoryTransient;
        c.paymentTransient = paymentTransient;
        c.shippingTransient = shippingTransient;
        c.declineRate = declineRate;
        c.shippingOutageFrom = shippingOutageFrom;
        c.shippingOutageTo = shippingOutageTo;
        c.inventoryService = inventoryService;
        c.paymentService = paymentService;
        c.shippingService = shippingService;
        c.serviceSigma = serviceSigma;
        c.trace = trace;
        return c;
    }
}
