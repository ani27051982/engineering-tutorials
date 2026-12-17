package microservices.outbox;

/**
 * Where the relay sends events: a message broker in production, an event bus in
 * the tests.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface EventPublisher {

    /**
     * Publishes one event.
     *
     * @param event the event
     * @throws RuntimeException if publishing failed (the event stays pending)
     */
    void publish(OutboxEvent event);
}
