package com.tutorials.outbox.broker;

/**
 * A message as the broker stores and delivers it.
 *
 * @param eventId       the outbox event id (the consumer's dedupe key)
 * @param aggregateId   the message key: one aggregate, one broker partition, one order
 * @param aggregateSeq  per-aggregate sequence number
 * @param type          event type ({@code DeadLettered} for a marker)
 * @param payload       event body
 * @param createdAtMs   when the business transaction committed
 * @param publishedAtMs when the broker accepted it
 * @param publishedBy   the relay that sent it
 * @param partition     broker partition
 * @param offset        position in that partition
 * @author Animesh Kumar Dubey
 */
public record Message(String eventId, String aggregateId, long aggregateSeq, String type, String payload,
                      long createdAtMs, long publishedAtMs, String publishedBy, int partition, long offset) {

    /**
     * A message before the broker assigns partition and offset.
     *
     * @param eventId      event id
     * @param aggregateId  key
     * @param aggregateSeq per-aggregate sequence
     * @param type         event type
     * @param payload      body
     * @param createdAtMs  commit time
     * @param publishedBy  relay id
     * @return the unsent message
     */
    public static Message of(String eventId, String aggregateId, long aggregateSeq, String type, String payload,
                             long createdAtMs, String publishedBy) {
        return new Message(eventId, aggregateId, aggregateSeq, type, payload, createdAtMs, 0, publishedBy, -1, -1);
    }

    Message placed(int partition, long offset, long publishedAtMs) {
        return new Message(eventId, aggregateId, aggregateSeq, type, payload, createdAtMs, publishedAtMs, publishedBy,
                partition, offset);
    }
}
