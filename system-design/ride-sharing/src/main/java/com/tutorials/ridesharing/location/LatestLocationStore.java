package com.tutorials.ridesharing.location;

import com.tutorials.ridesharing.geo.GeoPoint;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The latest known position of each driver, with a time to live.
 *
 * <p>Only the newest ping matters for dispatch, so this is a key-value store (in production
 * Redis with {@code SET key value EX ttl}, or an in-memory map per partition), not a log.
 * Two rules keep it honest:
 * <ul>
 *   <li><b>Newest wins by the driver's own sequence number</b>, not by arrival order. Pings
 *       travel over mobile networks and are retried, so an older ping can arrive after a
 *       newer one; applying it would move the car back in time. Per driver the store is
 *       therefore monotonic: a ping whose sequence is not above the stored one is dropped.</li>
 *   <li><b>A record expires</b> {@code ttl} after it was received. A driver whose phone died
 *       in a tunnel or who closed the app without going offline must stop being offered
 *       trips; with pings every 4 s, a TTL of 3 missed pings (12 to 15 s) is usual.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class LatestLocationStore {

    /**
     * One driver's latest position.
     *
     * @param driverId   the driver
     * @param point      where it was
     * @param seq        the driver app's ping sequence number
     * @param receivedAt when the server received it
     */
    public record LocationRecord(String driverId, GeoPoint point, long seq, Instant receivedAt) {
    }

    /** What {@link #put} did. */
    public enum PutResult {
        /** Stored (a new driver or a newer ping). */
        STORED,
        /** Dropped: not newer than the stored ping (a duplicate or a reordered ping). */
        STALE
    }

    private final Duration ttl;
    private final Map<String, LocationRecord> latest = new HashMap<>();

    /**
     * @param ttl how long a position stays valid without a newer ping
     */
    public LatestLocationStore(Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.ttl = ttl;
    }

    /**
     * Stores a ping if it is newer than what is stored.
     *
     * @param record the ping
     * @return {@code STORED} or {@code STALE}
     */
    public synchronized PutResult put(LocationRecord record) {
        LocationRecord old = latest.get(record.driverId());
        if (old != null && record.seq() <= old.seq()) {
            return PutResult.STALE;
        }
        latest.put(record.driverId(), record);
        return PutResult.STORED;
    }

    /**
     * @param driverId the driver
     * @param now      the current time
     * @return the position, unless it is missing or expired
     */
    public synchronized Optional<LocationRecord> get(String driverId, Instant now) {
        LocationRecord r = latest.get(driverId);
        if (r == null || expired(r, now)) {
            return Optional.empty();
        }
        return Optional.of(r);
    }

    /**
     * Removes every expired record (a periodic sweep; reads already hide them).
     *
     * @param now the current time
     * @return the drivers removed, sorted
     */
    public synchronized List<String> expire(Instant now) {
        List<String> gone = new ArrayList<>();
        latest.values().removeIf(r -> {
            if (expired(r, now)) {
                gone.add(r.driverId());
                return true;
            }
            return false;
        });
        gone.sort(null);
        return gone;
    }

    /**
     * Forgets a driver (went offline).
     *
     * @param driverId the driver
     */
    public synchronized void remove(String driverId) {
        latest.remove(driverId);
    }

    /** @return the number of stored records, expired ones included until the next sweep */
    public synchronized int size() {
        return latest.size();
    }

    /** @return the time to live */
    public Duration ttl() {
        return ttl;
    }

    private boolean expired(LocationRecord r, Instant now) {
        return !r.receivedAt().plus(ttl).isAfter(now);
    }
}
