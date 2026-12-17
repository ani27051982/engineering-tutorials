package microservices.outbox;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Wraps an event handler so each event id is processed at most once, turning at-least-once
 * delivery into effectively-once processing.
 *
 * <p>The id is recorded only after the handler succeeds: if the handler throws, a redelivery gets
 * another chance. In a real service the "seen ids" set lives in the same database transaction as
 * the handler's own writes.
 *
 * @author Animesh Kumar Dubey
 */
public final class IdempotentConsumer {

    private final Consumer<OutboxEvent> handler;
    private final Set<String> processedIds = new HashSet<>();
    private int duplicatesSkipped;

    /**
     * Creates the consumer.
     *
     * @param handler business logic to run once per event id
     */
    public IdempotentConsumer(Consumer<OutboxEvent> handler) {
        this.handler = handler;
    }

    /**
     * Handles a delivery.
     *
     * @param event the delivered event
     * @return true if processed now, false if it was a duplicate and skipped
     */
    public synchronized boolean accept(OutboxEvent event) {
        if (processedIds.contains(event.eventId())) {
            duplicatesSkipped++;
            return false;
        }
        handler.accept(event);
        processedIds.add(event.eventId());
        return true;
    }

    /**
     * Number of duplicate deliveries ignored so far.
     *
     * @return duplicate count
     */
    public synchronized int duplicatesSkipped() {
        return duplicatesSkipped;
    }
}
