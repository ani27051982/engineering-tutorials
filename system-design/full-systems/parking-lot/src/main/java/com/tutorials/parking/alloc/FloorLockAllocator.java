package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Pessimistic: take the floor's lock, read the floor's free spots, write one, release
 * ({@code SELECT ... FOR UPDATE} on a floor row, or a per-floor mutex in the site service).
 * Gates on different floors never wait for each other; gates on the same floor queue. The
 * write itself is still a compare-and-set, so a writer that forgot the lock (a sensor, a
 * reservation sweeper) cannot be silently overwritten.
 *
 * @author Animesh Kumar Dubey
 */
public final class FloorLockAllocator implements Allocator {

    private final AllocationStrategy strategy;

    /**
     * @param strategy candidates and floor order
     */
    public FloorLockAllocator(AllocationStrategy strategy) {
        this.strategy = strategy;
    }

    @Override
    public String name() {
        return "per-floor lock";
    }

    @Override
    public AllocationStrategy strategy() {
        return strategy;
    }

    @Override
    public Allocation allocate(Garage g, Vehicle v, String holder, SpotState target) {
        long waited = 0;
        int attempts = 0;
        int conflicts = 0;
        for (int floor : strategy.floorOrder(g, v, Allocator.salt(holder))) {
            ReentrantLock lock = g.floorLock(floor);
            long t0 = System.nanoTime();
            lock.lock();
            waited += System.nanoTime() - t0;
            try {
                Allocation a = tryFloor(g, v, floor, holder, target);
                attempts += a.attempts();
                conflicts += a.conflicts();
                if (a.ok()) {
                    return new Allocation(a.spot(), attempts, conflicts, waited);
                }
            } finally {
                lock.unlock();
            }
        }
        return Allocation.none(attempts, conflicts, waited);
    }

    /**
     * The part that runs while holding the floor's lock.
     *
     * @param g      garage
     * @param v      vehicle
     * @param floor  floor
     * @param holder ticket or reservation
     * @param target new state
     * @return a spot on that floor, or none if the floor has nothing that fits
     */
    public Allocation tryFloor(Garage g, Vehicle v, int floor, String holder, SpotState target) {
        List<Integer> c = strategy.candidatesOnFloor(g, v, floor, 1);
        if (c.isEmpty()) {
            return Allocation.none(0, 0, 0);
        }
        int spot = c.get(0);
        SpotSlot seen = g.slot(spot);
        if (seen.state() == SpotState.FREE && g.compareAndSet(spot, seen, target, holder)) {
            return new Allocation(spot, 1, 0, 0);
        }
        return Allocation.none(1, 1, 0);
    }
}
