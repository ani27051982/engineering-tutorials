package com.tutorials.writepolicies.policy;

/**
 * What a read or write returned to its caller.
 *
 * @param ok           true on success
 * @param value        the value read (null for writes, or for an item never written)
 * @param version      version read, or version written
 * @param source       where a read was served from ({@code cache}, {@code cache-wait},
 *                     {@code db}, {@code db-fallback}) or how a write was stored
 *                     ({@code db+cache}: database, then cache updated; {@code db+delete},
 *                     {@code db+tombstone}: database, then cache invalidated; {@code db},
 *                     {@code db, cache failed}, {@code cache+db}, {@code cache-dirty},
 *                     {@code db-fallback})
 * @param error        why it failed, or null
 * @param backPressure true if refused because the write-back buffer is full (HTTP 503)
 * @author Animesh Kumar Dubey
 */
public record Outcome(boolean ok, String value, long version, String source, String error, boolean backPressure) {

    static Outcome read(String value, long version, String source) {
        return new Outcome(true, value, version, source, null, false);
    }

    static Outcome written(long version, String source) {
        return new Outcome(true, null, version, source, null, false);
    }

    static Outcome failed(String error) {
        return new Outcome(false, null, 0, null, error, false);
    }

    static Outcome refused(String error) {
        return new Outcome(false, null, 0, null, error, true);
    }
}
