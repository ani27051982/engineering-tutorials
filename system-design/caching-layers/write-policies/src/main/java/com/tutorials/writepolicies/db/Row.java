package com.tutorials.writepolicies.db;

/**
 * One item: its key, its value and the version of the write that produced it.
 *
 * <p>Versions come from one monotonic {@link com.tutorials.writepolicies.policy.Versions}
 * source per deployment (think of a hybrid logical clock stamped on every write), so any
 * two copies of an item, in the database, in a cache node, in a write-back buffer or in a
 * write-ahead log, can be compared: the higher version is the newer value. Version 0 with
 * a {@code null} value means "never written".
 *
 * @param key     the item id
 * @param value   the value, {@code null} if the item was never written
 * @param version the write's version, 0 if never written
 * @author Animesh Kumar Dubey
 */
public record Row(String key, String value, long version) {

    /**
     * The row for an item that was never written.
     *
     * @param key the item id
     * @return value null, version 0
     */
    public static Row absent(String key) {
        return new Row(key, null, 0);
    }
}
