package com.tutorials.messagequeue.replication;

/**
 * One record in a replica's log. Besides the payload it carries what replication and
 * the idempotent producer need, exactly as Kafka's record batches do.
 *
 * @param offset             position in the partition
 * @param leaderEpoch        epoch of the leader that first appended it (used to find where a
 *                           follower's log diverges after a failover)
 * @param timestamp          append time in epoch milliseconds
 * @param key                optional key
 * @param value              payload
 * @param producerId         idempotent producer id, or -1
 * @param producerEpoch      producer epoch (a new instance of the same producer gets a higher one)
 * @param sequence           per-partition sequence number of this record, or -1
 * @param batchBaseSequence  sequence of the first record of the batch it came in, or -1
 *
 * @author Animesh Kumar Dubey
 */
public record LogEntry(long offset, int leaderEpoch, long timestamp, String key, String value, long producerId,
                       short producerEpoch, int sequence, int batchBaseSequence) {
}
