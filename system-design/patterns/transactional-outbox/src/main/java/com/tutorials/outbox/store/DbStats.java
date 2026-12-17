package com.tutorials.outbox.store;

/**
 * Database load counters, the numbers a DBA watches when someone adds a polling relay.
 *
 * @param statements  statements run (point reads, scans, writes)
 * @param scans       range scans (each claim query is one)
 * @param rowsScanned rows visited by range scans, sent and dead rows included
 * @param rowsWritten rows inserted, updated or deleted by commits
 * @param commits     committed transactions
 * @param conflicts   commits refused by an optimistic version check
 * @param walRecords  records currently kept in the write-ahead log
 * @author Animesh Kumar Dubey
 */
public record DbStats(long statements, long scans, long rowsScanned, long rowsWritten, long commits,
                      long conflicts, long walRecords) {
}
