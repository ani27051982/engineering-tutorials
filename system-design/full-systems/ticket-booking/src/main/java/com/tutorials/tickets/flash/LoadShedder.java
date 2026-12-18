// Author: Animesh Kumar Dubey
package com.tutorials.tickets.flash;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Decides whether a request is let in, given how loaded the service is.
 *
 * <p>With {@link Policy#FIFO} every request is equal and all are refused once the load
 * reaches the limit, so in a flash sale the seat-map refreshes of a million people crowd
 * out the few thousand checkouts that turn into money. With {@link Policy#PRIORITY} each
 * class has its own threshold: browsing is shed first (at half the limit), waiting-room
 * polls next (at 80%), checkout only at the limit; and a server that queues serves the
 * classes in that order.
 *
 * <p>Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadShedder {

    /** Request classes, most important first. */
    public enum Priority {
        /** Hold, checkout, confirm: the money path. */
        CHECKOUT,
        /** Waiting-room join and status polls. */
        QUEUE,
        /** Show listings and seat maps. */
        BROWSE
    }

    /** Admission policy. */
    public enum Policy {
        /** One threshold for everyone. */
        FIFO,
        /** Browse shed first, then queue polls, checkout last. */
        PRIORITY
    }

    private final Policy policy;
    private final int limit;
    private final Map<Priority, AtomicLong> admitted = new EnumMap<>(Priority.class);
    private final Map<Priority, AtomicLong> shed = new EnumMap<>(Priority.class);

    /**
     * @param policy policy
     * @param limit  load (requests in flight or queued) at which even checkout is refused
     */
    public LoadShedder(Policy policy, int limit) {
        this.policy = policy;
        this.limit = limit;
        for (Priority p : Priority.values()) {
            admitted.put(p, new AtomicLong());
            shed.put(p, new AtomicLong());
        }
    }

    /**
     * @param p    the request's class
     * @param load requests in flight or queued right now (this one excluded)
     * @return true to let it in, false to answer 503 at once
     */
    public boolean admit(Priority p, int load) {
        boolean ok = load < threshold(p);
        (ok ? admitted : shed).get(p).incrementAndGet();
        return ok;
    }

    /**
     * @param p a class
     * @return the load at which that class is refused
     */
    public int threshold(Priority p) {
        if (policy == Policy.FIFO) {
            return limit;
        }
        return switch (p) {
            case CHECKOUT -> limit;
            case QUEUE -> limit * 8 / 10;
            case BROWSE -> limit / 2;
        };
    }

    /** @return the policy */
    public Policy policy() {
        return policy;
    }

    /**
     * @param p a class
     * @return requests of that class let in
     */
    public long admitted(Priority p) {
        return admitted.get(p).get();
    }

    /**
     * @param p a class
     * @return requests of that class refused
     */
    public long shed(Priority p) {
        return shed.get(p).get();
    }
}
