package com.tutorials.kafka.broker;

/**
 * Error codes of the produce and fetch paths, named after Kafka's protocol errors.
 *
 * @author Animesh Kumar Dubey
 */
public enum Errors {
    /** Success. */
    NONE(false),
    /** The request went to a broker that is not (or no longer) the leader. */
    NOT_LEADER_OR_FOLLOWER(true),
    /** The partition has no leader at the moment (election pending or offline). */
    LEADER_NOT_AVAILABLE(true),
    /** acks=all, and the ISR is smaller than min.insync.replicas: refused before append. */
    NOT_ENOUGH_REPLICAS(true),
    /** acks=all: appended, but the ISR shrank below min.insync.replicas before it committed. */
    NOT_ENOUGH_REPLICAS_AFTER_APPEND(true),
    /** Idempotent producer: a sequence number gap, because an earlier batch is being retried. */
    OUT_OF_ORDER_SEQUENCE(true),
    /** Idempotent producer: this batch was already written; answered with its original offset. */
    DUPLICATE_SEQUENCE(false),
    /** No answer before request.timeout.ms (the broker died, or the response was lost). */
    REQUEST_TIMED_OUT(true),
    /** No such topic or partition. */
    UNKNOWN_TOPIC_OR_PARTITION(false),
    /** The offset is below the log start (deleted by retention) or past the end. */
    OFFSET_OUT_OF_RANGE(false);

    private final boolean retriable;

    Errors(boolean retriable) {
        this.retriable = retriable;
    }

    /** @return true if the producer should retry the batch */
    public boolean retriable() {
        return retriable;
    }
}
