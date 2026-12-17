package com.tutorials.outbox.outbox;

/**
 * One outbox row: the event, written in the same transaction as the business change, plus
 * the relay's bookkeeping (claim, lease, attempts, sent time).
 *
 * @param id              outbox id from the {@code outbox_id} sequence (handed out at insert,
 *                        so ids can commit out of order; see the cursor-poller regression)
 * @param partition       outbox partition, {@code hash(aggregateId) mod partitions}
 * @param eventId         globally unique event id, the consumer's dedupe key
 * @param aggregateId     the entity the event is about (an order id); ordering is per aggregate
 * @param aggregateSeq    1, 2, 3, ... per aggregate (the aggregate's version after the change)
 * @param type            for example {@code OrderCreated}, or {@code DeadLettered} for a marker
 * @param payload         the event body (JSON text)
 * @param createdAtMs     commit time, the start of the publish lag
 * @param status          {@code PENDING} until a relay marks it {@code SENT}
 * @param claimedBy       relay holding the claim, or null
 * @param claimToken      unique per claim; marking sent checks it (a fencing token)
 * @param leaseUntilMs    the claim expires here; another relay may then take the row
 * @param attempts        failed publish attempts
 * @param nextAttemptAtMs not claimable before this (jittered back-off after a failure)
 * @param sentAtMs        when it was marked sent (0 while pending)
 * @author Animesh Kumar Dubey
 */
public record OutboxEvent(long id, int partition, String eventId, String aggregateId, long aggregateSeq, String type,
                          String payload, long createdAtMs, Status status, String claimedBy, String claimToken,
                          long leaseUntilMs, int attempts, long nextAttemptAtMs, long sentAtMs) {

    /** Row status. */
    public enum Status {
        /** Waiting to be published (possibly claimed by a relay). */
        PENDING,
        /** Published and acknowledged; kept until the cleanup job deletes it. */
        SENT
    }

    /** The marker type that replaces a dead-lettered event, so consumers do not wait for it. */
    public static final String DEAD_LETTERED = "DeadLettered";

    /**
     * A new pending row.
     *
     * @param id           outbox id
     * @param partition    outbox partition
     * @param aggregateId  aggregate id
     * @param aggregateSeq per-aggregate sequence
     * @param type         event type
     * @param payload      event body
     * @param createdAtMs  commit time
     * @return the row
     */
    public static OutboxEvent pending(long id, int partition, String aggregateId, long aggregateSeq, String type,
                                      String payload, long createdAtMs) {
        return new OutboxEvent(id, partition, "evt-" + id, aggregateId, aggregateSeq, type, payload, createdAtMs,
                Status.PENDING, null, null, 0, 0, 0, 0);
    }

    /**
     * @param now the current time
     * @return true if no live claim holds the row
     */
    public boolean claimable(long now) {
        return status == Status.PENDING && (claimToken == null || leaseUntilMs <= now) && nextAttemptAtMs <= now;
    }

    /**
     * @param relay        relay id
     * @param token        claim token
     * @param leaseUntilMs lease end
     * @return this row claimed
     */
    public OutboxEvent claimed(String relay, String token, long leaseUntilMs) {
        return new OutboxEvent(id, partition, eventId, aggregateId, aggregateSeq, type, payload, createdAtMs, status,
                relay, token, leaseUntilMs, attempts, nextAttemptAtMs, sentAtMs);
    }

    /** @return this row with its claim released (not attempted) */
    public OutboxEvent released() {
        return new OutboxEvent(id, partition, eventId, aggregateId, aggregateSeq, type, payload, createdAtMs, status,
                null, null, 0, attempts, nextAttemptAtMs, sentAtMs);
    }

    /**
     * @param nextAttemptAtMs earliest next claim
     * @return this row released after a failed attempt
     */
    public OutboxEvent failedAttempt(long nextAttemptAtMs) {
        return new OutboxEvent(id, partition, eventId, aggregateId, aggregateSeq, type, payload, createdAtMs, status,
                null, null, 0, attempts + 1, nextAttemptAtMs, sentAtMs);
    }

    /**
     * @param at when the publish was acknowledged
     * @return this row marked sent
     */
    public OutboxEvent sent(long at) {
        return new OutboxEvent(id, partition, eventId, aggregateId, aggregateSeq, type, payload, createdAtMs,
                Status.SENT, claimedBy, claimToken, leaseUntilMs, attempts, nextAttemptAtMs, at);
    }

    /** @return the marker that takes this event's place after it was moved to the dead letter table */
    public OutboxEvent deadLetterMarker() {
        return new OutboxEvent(id, partition, eventId, aggregateId, aggregateSeq, DEAD_LETTERED, "", createdAtMs,
                Status.PENDING, null, null, 0, 0, 0, 0);
    }
}
