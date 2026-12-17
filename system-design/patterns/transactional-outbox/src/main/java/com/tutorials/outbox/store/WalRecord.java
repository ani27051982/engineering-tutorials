package com.tutorials.outbox.store;

/**
 * One record of the write-ahead log.
 *
 * <p>A transaction's changes are appended as {@code PUT} and {@code DELETE} records and
 * become durable and visible only when its {@code COMMIT} record follows. Recovery and
 * change data capture both read the log and ignore changes whose transaction never
 * committed. {@code SEQUENCE} records the value of a sequence when it is handed out (like
 * PostgreSQL, sequences are not transactional: an aborted transaction burns its value).
 *
 * @param lsn   log sequence number, increasing by one per record
 * @param txId  the transaction (0 for {@code SEQUENCE})
 * @param kind  what the record does
 * @param table table name, or the sequence name for {@code SEQUENCE}
 * @param key   row key (null for {@code COMMIT} and {@code SEQUENCE})
 * @param value the new row value for {@code PUT}, the {@code Long} for {@code SEQUENCE}
 * @author Animesh Kumar Dubey
 */
public record WalRecord(long lsn, long txId, Kind kind, String table, String key, Object value) {

    /** Record kinds. */
    public enum Kind {
        /** Insert or update of one row. */
        PUT,
        /** Delete of one row. */
        DELETE,
        /** The transaction's changes are now durable. */
        COMMIT,
        /** A sequence value was handed out. */
        SEQUENCE
    }
}
