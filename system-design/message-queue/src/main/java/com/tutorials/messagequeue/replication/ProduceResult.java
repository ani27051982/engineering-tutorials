package com.tutorials.messagequeue.replication;

import com.tutorials.messagequeue.log.TopicPartition;

/**
 * Outcome of one produce request (a batch of one or more records).
 *
 * @param partition     where it went
 * @param error         {@link ProduceError#NONE} on success
 * @param offset        offset of the first record (-1 on error); a duplicate gets its original offset
 * @param count         records in the batch
 * @param duplicate     true when the idempotent producer's retry was recognised and not appended again
 * @param highWatermark the leader's high watermark after the request
 *
 * @author Animesh Kumar Dubey
 */
public record ProduceResult(TopicPartition partition, ProduceError error, long offset, int count, boolean duplicate,
                            long highWatermark) {

    /** @return true on success */
    public boolean ok() {
        return error == ProduceError.NONE;
    }

    /** @return offset of the last record in the batch */
    public long lastOffset() {
        return offset + count - 1;
    }

    static ProduceResult failed(TopicPartition tp, ProduceError error, long hw) {
        return new ProduceResult(tp, error, -1, 0, false, hw);
    }
}
