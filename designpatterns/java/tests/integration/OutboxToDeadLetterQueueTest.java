package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import microservices.deadletterqueue.DeadLetter;
import microservices.deadletterqueue.DeadLetterQueue;
import microservices.deadletterqueue.Delivery;
import microservices.deadletterqueue.Outcome;
import microservices.deadletterqueue.RetryingConsumer;
import microservices.deadletterqueue.WorkQueue;
import microservices.idempotentconsumer.ConsumerTransaction;
import microservices.idempotentconsumer.IdempotentMessageConsumer;
import microservices.idempotentconsumer.Message;
import microservices.outbox.OrderRecord;
import microservices.outbox.OrderStore;
import microservices.outbox.OutboxRelay;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Transactional outbox -&gt; work queue with a dead letter queue -&gt; idempotent consumer.
 *
 * <p>A lost broker acknowledgement makes the relay publish an event twice; the idempotent consumer
 * charges it once. An order from a blocked customer cannot be billed: it is retried, then parked in
 * the dead letter queue while the other orders keep flowing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OutboxToDeadLetterQueueTest {

    private static final Set<String> BLOCKED = Set.of("mallory");

    private static void charge(Message message, ConsumerTransaction tx) {
        String[] parts = message.body().split(":"); // the outbox payload is "customer:totalCents"
        if (BLOCKED.contains(parts[0])) {
            throw new IllegalStateException("customer " + parts[0] + " is blocked");
        }
        tx.put(parts[0], tx.get(parts[0]) + Long.parseLong(parts[1]));
    }

    @Test
    void outboxDuplicatesAreChargedOnceAndPoisonGoesToTheDeadLetterQueue() {
        OrderStore store = new OrderStore();
        store.saveOrder(new OrderRecord("o1", "ann", 500));
        store.saveOrder(new OrderRecord("o2", "mallory", 900));
        store.saveOrder(new OrderRecord("o3", "ann", 250));

        WorkQueue queue = new WorkQueue();
        DeadLetterQueue dlq = new DeadLetterQueue();
        IdempotentMessageConsumer billing =
                new IdempotentMessageConsumer(OutboxToDeadLetterQueueTest::charge, () -> 0L, 60_000);
        RetryingConsumer consumer =
                new RetryingConsumer(queue, dlq, m -> billing.handle(new Message(m.messageId(), m.body())), 3);

        // The broker receives the first event but its acknowledgement is lost, so the relay leaves
        // it pending and publishes it again on the next run: an at-least-once duplicate.
        boolean[] loseAck = {true};
        OutboxRelay relay = new OutboxRelay(store, e -> {
            queue.publish(e.eventId(), e.payload());
            if (loseAck[0]) {
                loseAck[0] = false;
                throw new IllegalStateException("ack timeout");
            }
        });
        assertEquals(0, relay.runOnce());
        assertEquals(3, relay.runOnce());
        assertEquals(4, queue.depth());

        List<Delivery> deliveries = consumer.drain();
        assertEquals(750, billing.value("ann"));
        assertEquals(1, billing.duplicates());
        assertEquals(List.of("evt-1", "evt-1", "evt-3"), deliveries.stream()
                .filter(d -> d.outcome() == Outcome.ACKED).map(Delivery::messageId).toList());
        assertEquals(List.of(new DeadLetter("evt-2", "mallory:900", "customer mallory is blocked", 3)),
                dlq.entries());
        assertTrue(store.pendingEvents().isEmpty());
    }
}
