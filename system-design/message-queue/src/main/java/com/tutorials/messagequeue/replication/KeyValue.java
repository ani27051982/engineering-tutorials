package com.tutorials.messagequeue.replication;

/**
 * A record as the producer hands it over.
 *
 * @param key   optional key
 * @param value payload
 *
 * @author Animesh Kumar Dubey
 */
public record KeyValue(String key, String value) {

    /** Validates the value. */
    public KeyValue {
        if (value == null) {
            throw new IllegalArgumentException("value is required");
        }
    }
}
