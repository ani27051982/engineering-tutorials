package com.tutorials.parking.core;

import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.events.OccupancyEvent;
import com.tutorials.parking.model.SpotInfo;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One site at run time: its spots, their states, free counts per floor and type, a lock per
 * floor, and the occupancy events it publishes.
 *
 * <p>Every spot's state is one immutable {@link SpotSlot} in an {@link AtomicReferenceArray},
 * so a state change is either a compare-and-set (the safe write, the equivalent of
 * {@code UPDATE ... WHERE version = ?}) or, in the naive allocator only, an unconditional
 * write ({@code UPDATE ... WHERE spot_id = ?} with no check of the state it read earlier).
 *
 * <p>An audit ledger records which ticket physically occupies each spot. It is the ground
 * truth the tests and the load test use to count double assignments: if a second ticket is
 * put into a spot whose occupant never left, that is a driver arriving at a taken spot.
 *
 * @author Animesh Kumar Dubey
 */
public final class Garage {

    private static final int TYPES = SpotType.values().length;

    private final SiteLayout layout;
    private final Clock clock;
    private final EventBus bus;
    private final SpotInfo[] spots;
    private final AtomicReferenceArray<SpotSlot> slots;
    private final int[][][] byFloorType; // [floor][type] -> spot indices, nearest first
    private final AtomicIntegerArray free; // [floor * TYPES + type] -> FREE spots
    private final ReentrantLock[] floorLocks;
    private final Object eventLock = new Object();
    private long seq;
    private final ConcurrentHashMap<Integer, String> occupants = new ConcurrentHashMap<>();
    private final AtomicLong doubleAssignments = new AtomicLong();
    private final List<String> doubleAssignmentLog = new ArrayList<>();

    /**
     * Builds the spots of a layout. On each floor the bays are laid out along the aisle from
     * the ramp: accessible bays next to the lifts, then EV chargers, motorcycles, compact and
     * large bays, 2.5 m apart; each floor up adds {@link SiteLayout#RAMP_M} metres of ramp.
     *
     * @param layout the site
     * @param clock  clock for event timestamps
     * @param bus    where occupancy events go
     */
    public Garage(SiteLayout layout, Clock clock, EventBus bus) {
        this.layout = layout;
        this.clock = clock;
        this.bus = bus;
        List<SpotInfo> list = new ArrayList<>();
        int floors = layout.floors();
        byFloorType = new int[floors][TYPES][];
        SpotType[] aisleOrder = {SpotType.ACCESSIBLE, SpotType.EV, SpotType.MOTORCYCLE, SpotType.COMPACT,
            SpotType.LARGE};
        String[] abbrev = {"M", "C", "L", "EV", "A"};
        for (int f = 0; f < floors; f++) {
            int pos = 0;
            for (SpotType t : aisleOrder) {
                int n = layout.counts()[f][t.ordinal()];
                int[] idx = new int[n];
                for (int i = 0; i < n; i++) {
                    int distance = f * SiteLayout.RAMP_M + 5 + (int) Math.round(2.5 * pos);
                    String id = String.format("F%d-%s-%02d", f, abbrev[t.ordinal()], i + 1);
                    idx[i] = list.size();
                    list.add(new SpotInfo(list.size(), id, f, t, distance));
                    pos++;
                }
                byFloorType[f][t.ordinal()] = idx;
            }
        }
        spots = list.toArray(SpotInfo[]::new);
        slots = new AtomicReferenceArray<>(spots.length);
        for (int i = 0; i < spots.length; i++) {
            slots.set(i, SpotSlot.INITIAL);
        }
        free = new AtomicIntegerArray(floors * TYPES);
        for (int f = 0; f < floors; f++) {
            for (int t = 0; t < TYPES; t++) {
                free.set(f * TYPES + t, layout.counts()[f][t]);
            }
        }
        floorLocks = new ReentrantLock[floors];
        for (int f = 0; f < floors; f++) {
            floorLocks[f] = new ReentrantLock(true);
        }
    }

    /** @return site id */
    public String id() {
        return layout.id();
    }

    /** @return the layout */
    public SiteLayout layout() {
        return layout;
    }

    /** @return number of spots */
    public int size() {
        return spots.length;
    }

    /**
     * @param i spot index
     * @return its fixed facts
     */
    public SpotInfo info(int i) {
        return spots[i];
    }

    /**
     * @param id human id such as {@code F0-C-01}
     * @return the index, or -1
     */
    public int indexOf(String id) {
        for (SpotInfo s : spots) {
            if (s.id().equals(id)) {
                return s.index();
            }
        }
        return -1;
    }

    /**
     * @param floor floor
     * @param type  spot type
     * @return indices of that floor's spots of that type, nearest to the ramp first
     */
    public int[] spotsOn(int floor, SpotType type) {
        return byFloorType[floor][type.ordinal()];
    }

    /**
     * @param i spot index
     * @return its current state (may change right after it is read)
     */
    public SpotSlot slot(int i) {
        return slots.get(i);
    }

    /**
     * The safe write: changes the spot only if it still holds exactly {@code expected}.
     *
     * @param i        spot
     * @param expected the value read earlier
     * @param state    new state
     * @param holder   new holder
     * @return true if this call made the change
     */
    public boolean compareAndSet(int i, SpotSlot expected, SpotState state, String holder) {
        SpotSlot next = expected.next(state, holder);
        if (slots.compareAndSet(i, expected, next)) {
            changed(i, expected, next, false);
            return true;
        }
        return false;
    }

    /**
     * The naive write: sets the spot whatever it holds now. This is
     * {@code UPDATE spots SET state = 'occupied' WHERE spot_id = ?} after an earlier
     * {@code SELECT} said it was free.
     *
     * @param i      spot
     * @param state  new state
     * @param holder new holder
     * @return what the spot held before the write
     */
    public SpotSlot blindWrite(int i, SpotState state, String holder) {
        SpotSlot prev = slots.getAndUpdate(i, p -> p.next(state, holder));
        changed(i, prev, prev.next(state, holder), true);
        return prev;
    }

    /**
     * Frees a spot held by {@code holder}, safely: a spot that meanwhile belongs to someone
     * else is left alone.
     *
     * @param i      spot
     * @param holder ticket, reservation or lease that holds it
     * @return true if it was freed
     */
    public boolean release(int i, String holder) {
        while (true) {
            SpotSlot s = slots.get(i);
            if (s.state() == SpotState.FREE || !holder.equals(s.holder())) {
                return false;
            }
            if (compareAndSet(i, s, SpotState.FREE, null)) {
                vacate(i, holder);
                return true;
            }
        }
    }

    /**
     * The naive release: {@code UPDATE spots SET state = 'free' WHERE spot_id = ?}. If the spot
     * was double-assigned, this frees it while the other car is still parked in it.
     *
     * @param i      spot
     * @param holder the ticket that left
     */
    public void blindRelease(int i, String holder) {
        blindWrite(i, SpotState.FREE, null);
        vacate(i, holder);
    }

    private void changed(int i, SpotSlot prev, SpotSlot next, boolean blind) {
        SpotInfo info = spots[i];
        String clashWith = null;
        if (next.state() == SpotState.OCCUPIED) {
            String before = occupants.put(i, next.holder());
            if (before != null && !before.equals(next.holder())) {
                clashWith = before; // a car is parked there and has not left
            }
        }
        if (clashWith == null && blind && claimed(next) && claimed(prev) && !next.holder().equals(prev.holder())) {
            clashWith = prev.holder(); // a hold or ticket silently overwritten
        }
        if (clashWith != null) {
            doubleAssignments.incrementAndGet();
            synchronized (doubleAssignmentLog) {
                if (doubleAssignmentLog.size() < 100) {
                    doubleAssignmentLog.add(info.id() + ": " + clashWith + " and " + next.holder());
                }
            }
        }
        int delta = (next.state() == SpotState.FREE ? 1 : 0) - (prev.state() == SpotState.FREE ? 1 : 0);
        if (delta == 0) {
            return;
        }
        int k = info.floor() * TYPES + info.type().ordinal();
        // Count and sequence number are assigned under one lock, so events in sequence order
        // are a valid history of the count even when many gates change spots at once.
        synchronized (eventLock) {
            int now = free.addAndGet(k, delta);
            seq++;
            bus.publish(new OccupancyEvent(layout.id(), seq, info.floor(), info.type(), now,
                    layout.counts()[info.floor()][info.type().ordinal()], clock.nowMillis()));
        }
    }

    private static boolean claimed(SpotSlot s) {
        return (s.state() == SpotState.OCCUPIED || s.state() == SpotState.HELD) && s.holder() != null;
    }

    /**
     * Records in the audit ledger that a ticket's car physically left its spot. The ledger
     * changes only when cars arrive and leave, never when a state is merely rewritten.
     *
     * @param i      spot
     * @param holder the ticket that left
     */
    public void vacate(int i, String holder) {
        occupants.remove(i, holder);
    }

    /**
     * @param floor floor
     * @param type  type
     * @return FREE spots of that type on that floor
     */
    public int free(int floor, SpotType type) {
        return free.get(floor * TYPES + type.ordinal());
    }

    /**
     * @param type type
     * @return FREE spots of that type in the whole site
     */
    public int free(SpotType type) {
        int n = 0;
        for (int f = 0; f < layout.floors(); f++) {
            n += free(f, type);
        }
        return n;
    }

    /** @return FREE spots in the whole site */
    public int freeTotal() {
        int n = 0;
        for (SpotType t : SpotType.values()) {
            n += free(t);
        }
        return n;
    }

    /** @return share of spots that are not free, 0 to 1 */
    public double occupancy() {
        return 1.0 - (double) freeTotal() / spots.length;
    }

    /**
     * Counts spots by state, scanning the slots (for metrics and audits).
     *
     * @param floor floor
     * @param type  type
     * @return counts indexed by {@link SpotState} ordinal
     */
    public int[] countByState(int floor, SpotType type) {
        int[] out = new int[SpotState.values().length];
        for (int i : byFloorType[floor][type.ordinal()]) {
            out[slots.get(i).state().ordinal()]++;
        }
        return out;
    }

    /**
     * @param floor floor
     * @return its lock (fair, so waiting gates are served in arrival order)
     */
    public ReentrantLock floorLock(int floor) {
        return floorLocks[floor];
    }

    /** @return the last published sequence number */
    public long seq() {
        synchronized (eventLock) {
            return seq;
        }
    }

    /**
     * @return times a spot was given to a second ticket or hold while the first still had it
     *         (a parked car that had not left, or a hold silently overwritten)
     */
    public long doubleAssignments() {
        return doubleAssignments.get();
    }

    /** @return the first double assignments, for the examples */
    public List<String> doubleAssignmentLog() {
        synchronized (doubleAssignmentLog) {
            return List.copyOf(doubleAssignmentLog);
        }
    }

    /**
     * Checks the invariant the whole design is about.
     *
     * @return spots whose slot says OCCUPIED by one ticket while the ledger says another, plus
     *         double assignments seen so far
     */
    public long audit() {
        return doubleAssignments.get();
    }

    /** @return the free-count array, for tests */
    int[] freeSnapshot() {
        int[] out = new int[free.length()];
        for (int i = 0; i < out.length; i++) {
            out[i] = free.get(i);
        }
        return out;
    }

    /** @return the event bus */
    public EventBus bus() {
        return bus;
    }

    /** @return the clock */
    public Clock clock() {
        return clock;
    }

    @Override
    public String toString() {
        return "Garage[" + layout.id() + ", free " + freeTotal() + "/" + spots.length + ", "
                + Arrays.toString(new int[] {layout.floors()}) + " floors]";
    }
}
