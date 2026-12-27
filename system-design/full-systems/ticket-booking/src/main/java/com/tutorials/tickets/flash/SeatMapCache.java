// Author: Animesh Kumar Dubey
package com.tutorials.tickets.flash;

import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.SeatListener;
import com.tutorials.tickets.inventory.SeatStatus;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The seat map buyers look at. It is a view, eventually consistent with the hold service
 * (which is the strongly consistent truth): a seat shown free may already be gone, and the
 * hold request is what finds out.
 *
 * <p>Two ways to keep it fresh:
 * <ul>
 *   <li><b>Snapshot with a TTL</b>: {@link #snapshot} rebuilds the whole map from the hold
 *       service at most once per TTL per show and serves the cached copy in between. Cheap
 *       to serve, but a view can be up to TTL old when it is fetched, and it stays as it was
 *       while the buyer thinks.</li>
 *   <li><b>Deltas</b>: the cache listens to every seat change (it is a {@link SeatListener})
 *       and keeps the last changes per show with their version; a client that holds a
 *       snapshot asks only for {@link #deltasSince changes since its version} (or has them
 *       pushed over SSE or a WebSocket), so its map stays live while the buyer thinks.</li>
 * </ul>
 *
 * <p>Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class SeatMapCache implements SeatListener {

    /**
     * A cached map.
     *
     * @param showId  show
     * @param version the show's version when built
     * @param builtAt microseconds
     * @param status  one status per seat index
     */
    public record Snapshot(String showId, long version, long builtAt, SeatStatus[] status) {
    }

    /**
     * One change.
     *
     * @param version   show version after it
     * @param seatIndex seat
     * @param status    new status
     * @param at        microseconds
     */
    public record Delta(long version, int seatIndex, SeatStatus status, long at) {
    }

    private final HoldService holds;
    private final long ttlMicros;
    private final int keepDeltas;
    private final Map<String, Snapshot> cache = new ConcurrentHashMap<>();
    private final Map<String, Deque<Delta>> deltas = new ConcurrentHashMap<>();
    private final AtomicLong rebuilds = new AtomicLong();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong published = new AtomicLong();

    /**
     * @param holds      the hold service (registers itself as a listener)
     * @param ttlMicros  snapshot lifetime
     * @param keepDeltas changes kept per show for {@link #deltasSince}
     */
    public SeatMapCache(HoldService holds, long ttlMicros, int keepDeltas) {
        this.holds = holds;
        this.ttlMicros = ttlMicros;
        this.keepDeltas = keepDeltas;
        holds.addListener(this);
    }

    @Override
    public void onChange(String showId, int seatIndex, SeatStatus status, long version, long now) {
        Deque<Delta> d = deltas.computeIfAbsent(showId, k -> new ArrayDeque<>());
        synchronized (d) {
            d.addLast(new Delta(version, seatIndex, status, now));
            while (d.size() > keepDeltas) {
                d.pollFirst();
            }
        }
        published.incrementAndGet();
    }

    /**
     * The cached map, rebuilt when older than the TTL.
     *
     * @param showId show
     * @param now    microseconds
     * @return the snapshot
     */
    public Snapshot snapshot(String showId, long now) {
        Snapshot s = cache.get(showId);
        if (s != null && now - s.builtAt() < ttlMicros) {
            hits.incrementAndGet();
            return s;
        }
        synchronized (this) {
            s = cache.get(showId);
            if (s != null && now - s.builtAt() < ttlMicros) {
                hits.incrementAndGet();
                return s;
            }
            long v = holds.version(showId);
            s = new Snapshot(showId, v, now, holds.snapshot(showId, now));
            cache.put(showId, s);
            rebuilds.incrementAndGet();
            return s;
        }
    }

    /**
     * Changes after a version.
     *
     * @param showId  show
     * @param version the version the client has
     * @return the changes in order, or null when the client is too far behind, or has a
     *         version this show has not reached (a map from before a restart): it should
     *         fetch a snapshot
     */
    public List<Delta> deltasSince(String showId, long version) {
        if (version > holds.version(showId)) {
            return null;
        }
        Deque<Delta> d = deltas.get(showId);
        if (d == null) {
            return version >= holds.version(showId) ? List.of() : null;
        }
        synchronized (d) {
            if (!d.isEmpty() && d.peekFirst().version() > version + 1) {
                return null;
            }
            List<Delta> out = new ArrayList<>();
            for (Delta x : d) {
                if (x.version() > version) {
                    out.add(x);
                }
            }
            return out;
        }
    }

    /**
     * @param s a snapshot
     * @return seats per status
     */
    public static Map<SeatStatus, Integer> counts(Snapshot s) {
        Map<SeatStatus, Integer> m = new java.util.EnumMap<>(SeatStatus.class);
        for (SeatStatus st : SeatStatus.values()) {
            m.put(st, 0);
        }
        for (SeatStatus st : s.status()) {
            m.merge(st, 1, Integer::sum);
        }
        return m;
    }

    /** @return snapshots rebuilt */
    public long rebuilds() {
        return rebuilds.get();
    }

    /** @return snapshots served from the cache */
    public long hits() {
        return hits.get();
    }

    /** @return changes received */
    public long published() {
        return published.get();
    }
}
