package com.tutorials.kafka.core;

/**
 * A record as the producer sends it, before the broker gives it an offset.
 *
 * @param key             key, or null
 * @param value           value, or null for a tombstone
 * @param timestampMicros create time
 * @author Animesh Kumar Dubey
 */
public record Message(String key, String value, long timestampMicros) {

    /** @return size in bytes, the same estimate the log uses */
    public int sizeBytes() {
        return com.tutorials.kafka.log.Record.OVERHEAD + (key == null ? 0 : key.length())
                + (value == null ? 0 : value.length());
    }
}
