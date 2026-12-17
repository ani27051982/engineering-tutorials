package microservices.outbox;

/**
 * A row of the outbox table: an event waiting to be published.
 *
 * @param eventId unique id, used by consumers to de-duplicate
 * @param aggregateId id of the entity the event is about (the order id)
 * @param type event type such as {@code order.created}
 * @param payload event body
 *
 * @author Animesh Kumar Dubey
 */
public record OutboxEvent(String eventId, String aggregateId, String type, String payload) {
}
