package com.tutorials.messagequeue.replication;

/**
 * Why a produce request failed (the names follow Kafka's error codes).
 *
 * @author Animesh Kumar Dubey
 */
public enum ProduceError {
    /** Success. */
    NONE,
    /** The request went to a broker that is not (or no longer) the leader: refresh metadata, retry. */
    NOT_LEADER_OR_FOLLOWER,
    /** No replica can lead (all in-sync replicas are down and unclean election is off). */
    LEADER_NOT_AVAILABLE,
    /** {@code acks=all} but the in-sync replica set is smaller than {@code min.insync.replicas}. */
    NOT_ENOUGH_REPLICAS,
    /** Idempotent producer: the sequence number skips ahead (an earlier batch is missing). */
    OUT_OF_ORDER_SEQUENCE,
    /** Idempotent producer: an older producer epoch (a zombie producer instance). */
    INVALID_PRODUCER_EPOCH,
    /** {@code acks=all}: appended, but the followers did not confirm in time. */
    REQUEST_TIMED_OUT;

    /** @return true when the producer should retry (all but the epoch fence) */
    public boolean retriable() {
        return this != NONE && this != INVALID_PRODUCER_EPOCH;
    }
}
