package com.tutorials.saga.bus;

/**
 * One message on the bus.
 *
 * <p>Ids are deterministic, never random: a command is {@code <sagaId>/<step>} (the same
 * on every retry, so a participant that has seen it replays its first answer), a reply is
 * {@code <commandId>/reply}, an event is {@code <sagaId>/<KIND>}. A duplicate made by the
 * bus or a retry by the sender therefore carries the same id, which is what makes
 * deduplication by message id possible.
 *
 * @param id        message id (the deduplication key)
 * @param kind      type
 * @param sagaId    saga it belongs to (the correlation id in logs)
 * @param partition the saga's partition (replies are routed to its current owner)
 * @param order     the order data
 * @param outcome   for replies: the answer
 * @param reason    for replies and refusals: why
 * @param replyTo   for replies: the command id answered
 * @author Animesh Kumar Dubey
 */
public record Message(String id, Kind kind, String sagaId, int partition, OrderDetails order, Outcome outcome,
                      String reason, String replyTo) {

    /**
     * @param id        command id
     * @param kind      a command kind
     * @param sagaId    saga
     * @param partition partition
     * @param order     order data
     * @return a command
     */
    public static Message command(String id, Kind kind, String sagaId, int partition, OrderDetails order) {
        return new Message(id, kind, sagaId, partition, order, null, null, null);
    }

    /**
     * @param command the command answered
     * @param outcome the answer
     * @param reason  why (may be null)
     * @return the reply
     */
    public static Message reply(Message command, Outcome outcome, String reason) {
        return new Message(command.id() + "/reply", Kind.REPLY, command.sagaId(), command.partition(),
                command.order(), outcome, reason, command.id());
    }

    /**
     * @param kind      an event kind
     * @param sagaId    saga
     * @param partition partition
     * @param order     order data
     * @param reason    why (for refusals), or null
     * @return the event, with id {@code <sagaId>/<KIND>}
     */
    public static Message event(Kind kind, String sagaId, int partition, OrderDetails order, String reason) {
        return new Message(sagaId + "/" + kind.name(), kind, sagaId, partition, order, null, reason, null);
    }

    /** @return the topic an event is published on (its kind) */
    public String topic() {
        return kind.name();
    }
}
