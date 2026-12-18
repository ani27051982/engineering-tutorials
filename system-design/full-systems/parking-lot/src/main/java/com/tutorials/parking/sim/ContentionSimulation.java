package com.tutorials.parking.sim;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.AllocationStrategy;
import com.tutorials.parking.alloc.Allocator;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.FloorLockAllocator;
import com.tutorials.parking.alloc.NaiveAllocator;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A booking burst against one garage, on a virtual clock: tickets for tonight's concert go on
 * sale and the app books 300 spots in a 360-spot garage at 50, 400 or 2,000 requests per
 * second. Every booking claims a spot on the service (database operation median 1 ms), so this
 * is where the allocators really differ:
 * <ul>
 *   <li>naive: read a free spot, then write it (two operations, nothing checked at write time),</li>
 *   <li>per-floor lock: queue for the floor's lock, read and claim while holding it,</li>
 *   <li>compare-and-set: read 4 candidates, CAS them, re-read after a lost race.</li>
 * </ul>
 * Strategies matter too: "nearest" sends everyone to the same few spots on floor 0 (one hot
 * lock, many lost races); "spread" sends requests to different floors.
 *
 * @author Animesh Kumar Dubey
 */
public final class ContentionSimulation {

    /** Bookings per run. */
    public static final int BOOKINGS = 300;

    private static final long SECOND = 1_000_000L;

    /**
     * @param mode     {@code naive}, {@code floor-lock} or {@code cas}
     * @param strategy {@code nearest} or {@code spread}
     */
    public record Mode(String mode, String strategy) {
        /** @return label */
        public String label() {
            return mode + " / " + strategy;
        }
    }

    /** @return the modes compared */
    public static List<Mode> modes() {
        return List.of(new Mode("naive", "nearest"), new Mode("floor-lock", "nearest"),
                new Mode("floor-lock", "spread"), new Mode("cas", "nearest"), new Mode("cas", "spread"));
    }

    /** @return the request rates compared */
    public static int[] rates() {
        return new int[] {50, 400, 2_000};
    }

    private final VirtualClock clock = new VirtualClock(RushSimulation.EPOCH_MILLIS);
    private final EventLoop loop = new EventLoop(clock);
    private final Rand rand;
    private final Garage g;
    private final Allocator allocator;
    private final long[] floorFreeAt;
    private final Stats latency = new Stats();
    private final Stats lockWait = new Stats();
    private long booked;
    private long failed;
    private long conflicts;
    private long casRounds;
    private long lastDone;

    private ContentionSimulation(Mode m, long seed) {
        rand = new Rand(seed);
        SiteLayout l = SiteLayout.uniform("arena", "Arena Garage", new GeoPoint(52.0, 5.0), 4,
                SiteLayout.standardFloor());
        g = new Garage(l, clock, new EventBus());
        allocator = Allocator.named(m.mode(), AllocationStrategy.named(m.strategy()));
        floorFreeAt = new long[l.floors()];
    }

    /**
     * One run.
     *
     * @param m    mode
     * @param rate requests per second (Poisson arrivals)
     * @param seed seed
     * @return the result row
     */
    public static Map<String, Object> run(Mode m, int rate, long seed) {
        return new ContentionSimulation(m, seed).go(m, rate);
    }

    /**
     * Every mode at every rate.
     *
     * @param seed seed
     * @return rows
     */
    public static List<Map<String, Object>> sweep(long seed) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int rate : rates()) {
            for (Mode m : modes()) {
                rows.add(run(m, rate, seed));
            }
        }
        return rows;
    }

    private long db() {
        return (long) rand.lognormal(1_000, 0.4);
    }

    private Map<String, Object> go(Mode m, int rate) {
        long t = 0;
        for (int i = 0; i < BOOKINGS; i++) {
            t += (long) (rand.exp(rate) * SECOND);
            String holder = "arena-R" + String.format("%05d", i + 1);
            Vehicle v = Vehicle.car("B" + (i + 1));
            long at = t;
            loop.at(at, () -> book(m, v, holder, at));
        }
        loop.run();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("ratePerSecond", rate);
        r.put("allocator", m.mode());
        r.put("strategy", m.strategy());
        r.put("booked", booked);
        r.put("failed", failed);
        r.put("doubleAssignedSpots", g.doubleAssignments());
        r.put("casConflicts", conflicts);
        r.put("conflictsPerBooking", booked == 0 ? 0.0 : Math.round(conflicts * 100.0 / booked) / 100.0);
        r.put("lockWaitP99Ms", lockWait.ms(0.99));
        r.put("p50Ms", latency.ms(0.50));
        r.put("p99Ms", latency.ms(0.99));
        r.put("achievedPerSecond", lastDone == 0 ? 0 : Math.round(booked * (double) SECOND / lastDone));
        return r;
    }

    private void done(long start, boolean ok) {
        latency.add(loop.now() - start);
        lastDone = Math.max(lastDone, loop.now());
        if (ok) {
            booked++;
        } else {
            failed++;
        }
    }

    private void book(Mode m, Vehicle v, String holder, long start) {
        switch (m.mode()) {
            case "naive" -> loop.after(db(), () -> {
                List<Allocator.Observed> plan = allocator.plan(g, v, 1, Allocator.salt(holder));
                if (plan.isEmpty()) {
                    done(start, false);
                    return;
                }
                loop.after(db(), () -> {
                    ((NaiveAllocator) allocator).commit(g, plan, holder, SpotState.HELD);
                    done(start, true);
                });
            });
            case "floor-lock" -> locked(v, holder, start, 0,
                    allocator.strategy().floorOrder(g, v, Allocator.salt(holder)));
            default -> cas(v, holder, start, 0);
        }
    }

    private void cas(Vehicle v, String holder, long start, int round) {
        loop.after(db(), () -> {
            casRounds++;
            List<Allocator.Observed> plan = allocator.plan(g, v, CasAllocator.CANDIDATES, Allocator.salt(holder) + round);
            if (plan.isEmpty() || round >= CasAllocator.MAX_ROUNDS) {
                done(start, false);
                return;
            }
            loop.after(db(), () -> {
                Allocation a = ((CasAllocator) allocator).commit(g, plan, holder, SpotState.HELD);
                conflicts += a.conflicts();
                if (a.ok()) {
                    done(start, true);
                } else {
                    cas(v, holder, start, round + 1);
                }
            });
        });
    }

    private void locked(Vehicle v, String holder, long start, int idx, List<Integer> floors) {
        if (idx >= floors.size()) {
            done(start, false);
            return;
        }
        int floor = floors.get(idx);
        long now = loop.now();
        long begin = Math.max(now, floorFreeAt[floor]);
        long hold = db() + db();
        floorFreeAt[floor] = begin + hold;
        lockWait.add(begin - now);
        loop.at(begin + hold, () -> {
            Allocation a = ((FloorLockAllocator) allocator).tryFloor(g, v, floor, holder, SpotState.HELD);
            if (a.ok()) {
                done(start, true);
            } else {
                locked(v, holder, start, idx + 1, floors);
            }
        });
    }
}
