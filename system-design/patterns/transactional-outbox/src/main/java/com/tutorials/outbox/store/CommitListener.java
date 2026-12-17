package com.tutorials.outbox.store;

/**
 * Told about every row change a commit applies, in log order (used to keep cheap
 * counters such as pending outbox rows per partition, the way a database keeps table
 * statistics).
 *
 * @author Animesh Kumar Dubey
 */
public interface CommitListener {

    /**
     * One applied change.
     *
     * @param table  table name
     * @param key    row key
     * @param before old value, or null for an insert
     * @param after  new value, or null for a delete
     */
    void onChange(String table, String key, Object before, Object after);

    /** The tables were rebuilt by recovery; recount from scratch. */
    default void onReset() {
    }
}
