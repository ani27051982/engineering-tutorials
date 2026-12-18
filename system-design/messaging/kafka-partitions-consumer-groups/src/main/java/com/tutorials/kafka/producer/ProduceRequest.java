package com.tutorials.kafka.producer;

import java.util.List;

/**
 * One produce request: batches for partitions led by one broker.
 *
 * @param id          request id, unique per producer
 * @param broker      leader broker it goes to
 * @param batches     at most one batch per partition
 * @param sentMicros  when it was sent
 * @param wireBytes   bytes on the wire
 * @param expectsResponse false for acks=0
 * @author Animesh Kumar Dubey
 */
public record ProduceRequest(long id, int broker, List<Batch> batches, long sentMicros, int wireBytes,
                             boolean expectsResponse) {

    /** @return records in the request */
    public int records() {
        int n = 0;
        for (Batch b : batches) {
            n += b.size();
        }
        return n;
    }
}
