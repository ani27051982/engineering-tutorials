package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import java.util.List;

/**
 * Check-then-set, the bug this lesson is built around:
 * <pre>
 *   spot = SELECT ... WHERE state = 'free' ORDER BY distance LIMIT 1   -- check
 *   UPDATE spots SET state = 'occupied', ticket = ? WHERE spot_id = ?  -- set
 * </pre>
 * Nothing stops a second gate from running its check between this gate's check and set; both
 * then write the same spot and two drivers are sent to it. A hook between the two steps lets a
 * test force that interleaving deterministically.
 *
 * @author Animesh Kumar Dubey
 */
public final class NaiveAllocator implements Allocator {

    private final AllocationStrategy strategy;
    private final Runnable betweenCheckAndSet;

    /**
     * @param strategy candidates
     */
    public NaiveAllocator(AllocationStrategy strategy) {
        this(strategy, () -> { });
    }

    /**
     * @param strategy           candidates
     * @param betweenCheckAndSet runs after the read and before the write (tests park two
     *                           threads here)
     */
    public NaiveAllocator(AllocationStrategy strategy, Runnable betweenCheckAndSet) {
        this.strategy = strategy;
        this.betweenCheckAndSet = betweenCheckAndSet;
    }

    @Override
    public String name() {
        return "naive check-then-set";
    }

    @Override
    public AllocationStrategy strategy() {
        return strategy;
    }

    @Override
    public boolean conditionalRelease() {
        return false;
    }

    @Override
    public Allocation allocate(Garage g, Vehicle v, String holder, SpotState target) {
        List<Observed> plan = plan(g, v, 1, Allocator.salt(holder));
        if (plan.isEmpty()) {
            return Allocation.none(0, 0, 0);
        }
        betweenCheckAndSet.run();
        return commit(g, plan, holder, target);
    }

    /**
     * The write phase: writes the first candidate whatever it holds now.
     *
     * @param g      garage
     * @param plan   what the read saw
     * @param holder ticket or reservation
     * @param target new state
     * @return always the first candidate
     */
    public Allocation commit(Garage g, List<Observed> plan, String holder, SpotState target) {
        int spot = plan.get(0).spot();
        g.blindWrite(spot, target, holder);
        return new Allocation(spot, 1, 0, 0);
    }
}
