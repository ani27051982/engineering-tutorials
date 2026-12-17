package com.tutorials.messagequeue.log;

import java.nio.charset.StandardCharsets;

/**
 * One record stored in a partition.
 *
 * @param offset    position in the partition, assigned by the log (0, 1, 2, ...)
 * @param timestamp milliseconds since the epoch when the broker appended it (from the injected clock)
 * @param key       optional key; records with the same key always land in the same partition
 * @param value     the payload
 *
 * @author Animesh Kumar Dubey
 */
public record Record(long offset, long timestamp, String key, String value) {

    /** Validates the fields. */
    public Record {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0");
        }
        if (value == null) {
            throw new IllegalArgumentException("value is required");
        }
    }

    /**
     * Bytes this record counts for in size-based retention: UTF-8 key plus value.
     * Real brokers also count headers and batch overhead; leaving those out keeps the
     * worked examples easy to follow by hand.
     *
     * @return the payload size in bytes
     */
    public int sizeBytes() {
        return sizeOf(key, value);
    }

    /**
     * Size of a record that is not built yet (used before appending, to decide whether
     * to roll a new segment).
     *
     * @param key   optional key
     * @param value payload
     * @return UTF-8 bytes of key plus value
     */
    public static int sizeOf(String key, String value) {
        int keyBytes = key == null ? 0 : key.getBytes(StandardCharsets.UTF_8).length;
        return keyBytes + value.getBytes(StandardCharsets.UTF_8).length;
    }
}
