package com.tutorials.changelog.consistency;

import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Knows when each key changed, so it can say how old an answer is. An answer read at version v is
 * stale when the key had a newer change that was committed before the read began; its staleness is
 * the time since the first such commit. This is the measuring instrument, not part of the design:
 * the caches never ask it.
 *
 * @author Animesh Kumar Dubey
 */
public final class StalenessTracker {

    private final int changesPerKey;
    private final Map<String, TreeMap<Long, Long>> changes = new HashMap<>();
    private long staleReads;
    private long longest;

    /**
     * Creates a tracker.
     *
     * @param changesPerKey commits remembered per key; the age of an answer older than all of them
     *                      is counted from the oldest one remembered
     */
    public StalenessTracker(int changesPerKey) {
        this.changesPerKey = changesPerKey;
    }

    /**
     * Records a commit.
     *
     * @param change the change
     */
    public synchronized void committed(Change change) {
        for (String key : CacheKeys.of(change)) {
            TreeMap<Long, Long> versions = changes.computeIfAbsent(key, k -> new TreeMap<>());
            versions.put(change.version(), change.committedAt());
            if (versions.size() > changesPerKey) {
                versions.pollFirstEntry();
            }
        }
    }

    /**
     * Judges an answered read.
     *
     * @param key     what was read
     * @param version version of the answer
     * @param began   when the read began
     * @return how stale it is in microseconds, 0 for a fresh answer
     */
    public synchronized long read(String key, long version, long began) {
        Map.Entry<Long, Long> missed = changes.getOrDefault(key, new TreeMap<>()).higherEntry(version);
        if (missed == null || missed.getValue() >= began) {
            return 0;
        }
        long age = began - missed.getValue();
        staleReads++;
        longest = Math.max(longest, age);
        return age;
    }

    /** @return stale answers seen */
    public synchronized long staleReads() {
        return staleReads;
    }

    /** @return the largest staleness seen, in microseconds */
    public synchronized long longestMicros() {
        return longest;
    }
}
