package com.tutorials.kafka.log;

/**
 * One record in a partition log. Immutable, so a follower's copy can share it with the
 * leader's.
 *
 * @param offset          position in the partition, assigned by the leader on append
 * @param key             key, or null (no key)
 * @param value           value, or null for a tombstone (a delete on a compacted topic)
 * @param timestampMicros create time set by the producer (virtual or wall clock)
 * @param producerId      idempotent producer id, or -1
 * @param sequence        per-partition sequence number of an idempotent producer, or -1
 * @param leaderEpoch     epoch of the leader that appended it (used to truncate a
 *                        diverged replica after a leader change)
 * @author Animesh Kumar Dubey
 */
public record Record(long offset, String key, String value, long timestampMicros, long producerId, int sequence,
                     int leaderEpoch) {

    /** Fixed per-record overhead in bytes (offset delta, timestamp delta, lengths, headers). */
    public static final int OVERHEAD = 26;

    /** @return approximate size on disk in bytes (ASCII keys and values) */
    public int sizeBytes() {
        return OVERHEAD + (key == null ? 0 : key.length()) + (value == null ? 0 : value.length());
    }

    /** @return true for a tombstone */
    public boolean tombstone() {
        return value == null;
    }
}
