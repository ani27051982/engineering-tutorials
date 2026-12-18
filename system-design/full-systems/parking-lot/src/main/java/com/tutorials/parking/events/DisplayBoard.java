package com.tutorials.parking.events;

import com.tutorials.parking.model.SpotType;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The LED board at the ramp of one floor ("COMPACT 12, EV 3, ACCESSIBLE FULL"). It is an
 * observer of {@link OccupancyEvent}s for its site and floor.
 *
 * <p>It keeps, per spot type, the count with the highest sequence number seen. With
 * {@code applyDeltas} set it instead adds the change between consecutive counts it receives,
 * which is what a board fed "car in, car out" messages does; that mode exists only to show
 * the drift in the bug test.
 *
 * @author Animesh Kumar Dubey
 */
public final class DisplayBoard implements Consumer<OccupancyEvent> {

    private final String siteId;
    private final int floor;
    private final boolean applyDeltas;
    private final Map<SpotType, long[]> shown = new EnumMap<>(SpotType.class); // {free, seq, lastSeenFree}

    /**
     * @param siteId      site
     * @param floor       floor
     * @param capacity    capacity per type on this floor, indexed by ordinal (initially all free)
     * @param applyDeltas the buggy delta mode
     */
    public DisplayBoard(String siteId, int floor, int[] capacity, boolean applyDeltas) {
        this.siteId = siteId;
        this.floor = floor;
        this.applyDeltas = applyDeltas;
        for (SpotType t : SpotType.values()) {
            shown.put(t, new long[] {capacity[t.ordinal()], 0, capacity[t.ordinal()]});
        }
    }

    @Override
    public synchronized void accept(OccupancyEvent e) {
        if (!e.siteId().equals(siteId) || e.floor() != floor) {
            return;
        }
        long[] s = shown.get(e.type());
        if (applyDeltas) {
            // "the count went from what I last saw to this": correct only if nothing is lost or reordered
            s[0] += e.free() - s[2];
            s[2] = e.free();
            s[1] = Math.max(s[1], e.seq());
            return;
        }
        if (e.seq() > s[1]) {
            s[0] = e.free();
            s[1] = e.seq();
        }
    }

    /**
     * @param t spot type
     * @return free spots shown
     */
    public synchronized long free(SpotType t) {
        return shown.get(t)[0];
    }

    /** @return the floor */
    public int floor() {
        return floor;
    }

    /** @return what the board shows, per type label ("FULL" when 0) */
    public synchronized Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (SpotType t : SpotType.values()) {
            long f = shown.get(t)[0];
            m.put(t.label(), f <= 0 ? "FULL" : f);
        }
        return m;
    }
}
