package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import java.util.List;

/**
 * Optimistic: read candidates, then claim one with compare-and-set on its version
 * ({@code UPDATE spots SET state = 'occupied', version = version + 1 WHERE spot_id = ? AND
 * version = ?}, one row updated or none). A lost race costs one more write on the next
 * candidate, never a wrong answer. No locks are held while waiting for anything.
 *
 * @author Animesh Kumar Dubey
 */
public final class CasAllocator implements Allocator {

    /** Candidates read per round. */
    public static final int CANDIDATES = 4;
    /** Rounds of read and claim before giving up (each round re-reads). */
    public static final int MAX_ROUNDS = 8;

    private final AllocationStrategy strategy;

    /**
     * @param strategy candidates
     */
    public CasAllocator(AllocationStrategy strategy) {
        this.strategy = strategy;
    }

    @Override
    public String name() {
        return "compare-and-set";
    }

    @Override
    public AllocationStrategy strategy() {
        return strategy;
    }

    @Override
    public Allocation allocate(Garage g, Vehicle v, String holder, SpotState target) {
        int attempts = 0;
        int conflicts = 0;
        long salt = Allocator.salt(holder);
        for (int round = 0; round < MAX_ROUNDS; round++) {
            List<Observed> plan = plan(g, v, CANDIDATES, salt + round);
            if (plan.isEmpty()) {
                return Allocation.none(attempts, conflicts, 0);
            }
            Allocation a = commit(g, plan, holder, target);
            attempts += a.attempts();
            conflicts += a.conflicts();
            if (a.ok()) {
                return new Allocation(a.spot(), attempts, conflicts, 0);
            }
        }
        return Allocation.none(attempts, conflicts, 0);
    }

    /**
     * The write phase: compare-and-set each candidate against the value read, first win
     * returns.
     *
     * @param g      garage
     * @param plan   what the read saw
     * @param holder ticket or reservation
     * @param target new state
     * @return the claimed spot, or none with the number of lost races
     */
    public Allocation commit(Garage g, List<Observed> plan, String holder, SpotState target) {
        int conflicts = 0;
        int attempts = 0;
        for (Observed o : plan) {
            attempts++;
            if (g.compareAndSet(o.spot(), o.seen(), target, holder)) {
                return new Allocation(o.spot(), attempts, conflicts, 0);
            }
            conflicts++;
        }
        return Allocation.none(attempts, conflicts, 0);
    }
}
