package unit.microservices.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import microservices.outbox.IdempotentConsumer;
import microservices.outbox.OrderRecord;
import microservices.outbox.OrderStore;
import microservices.outbox.OutboxEvent;
import microservices.outbox.OutboxRelay;
import microservices.outbox.StoreWriteException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Outbox.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OutboxTest {

    private final OrderStore store = new OrderStore();

    @Test
    void savingAnOrderAppendsItsEvent() {
        OutboxEvent e = store.saveOrder(new OrderRecord("o1", "ann", 500));
        assertEquals(new OutboxEvent("evt-1", "o1", "order.created", "ann:500"), e);
        assertTrue(store.findOrder("o1").isPresent());
        assertEquals(List.of(e), store.pendingEvents());
    }

    @Test
    void failedOrderWriteKeepsNeither() {
        store.failNextOrderWrite();
        assertThrows(StoreWriteException.class, () -> store.saveOrder(new OrderRecord("o1", "ann", 500)));
        assertEquals(0, store.orderCount());
        assertEquals(0, store.outboxSize());
    }

    @Test
    void failedOutboxWriteRollsBackTheOrderToo() {
        store.failNextOutboxWrite();
        assertThrows(StoreWriteException.class, () -> store.saveOrder(new OrderRecord("o1", "ann", 500)));
        assertEquals(0, store.orderCount());
        assertEquals(0, store.outboxSize());
        // The rollback also returns the event id, so the next commit is evt-1, not evt-2.
        assertEquals("evt-1", store.saveOrder(new OrderRecord("o1", "ann", 500)).eventId());
    }

    @Test
    void duplicateOrderIdIsRejected() {
        store.saveOrder(new OrderRecord("o1", "ann", 500));
        assertThrows(IllegalArgumentException.class, () -> store.saveOrder(new OrderRecord("o1", "bob", 1)));
        assertEquals(1, store.outboxSize());
    }

    @Test
    void relayPublishesInOrderAndMarksSent() {
        store.saveOrder(new OrderRecord("o1", "ann", 1));
        store.saveOrder(new OrderRecord("o2", "bob", 2));
        List<String> published = new ArrayList<>();
        OutboxRelay relay = new OutboxRelay(store, e -> published.add(e.eventId()));
        assertEquals(2, relay.runOnce());
        assertEquals(List.of("evt-1", "evt-2"), published);
        assertEquals(0, relay.runOnce());
        assertTrue(store.pendingEvents().isEmpty());
    }

    @Test
    void publishFailureStopsTheRunAndKeepsLaterEventsPending() {
        store.saveOrder(new OrderRecord("o1", "ann", 1));
        store.saveOrder(new OrderRecord("o2", "bob", 2));
        List<String> published = new ArrayList<>();
        boolean[] failOnce = {true};
        OutboxRelay relay = new OutboxRelay(store, e -> {
            if (failOnce[0]) {
                failOnce[0] = false;
                throw new IllegalStateException("broker down");
            }
            published.add(e.eventId());
        });
        assertEquals(0, relay.runOnce());
        assertEquals(2, store.pendingEvents().size());
        assertEquals(2, relay.runOnce());
        assertEquals(List.of("evt-1", "evt-2"), published);
    }

    @Test
    void idempotentConsumerSkipsDuplicates() {
        List<String> handled = new ArrayList<>();
        IdempotentConsumer consumer = new IdempotentConsumer(e -> handled.add(e.eventId()));
        OutboxEvent e = new OutboxEvent("evt-1", "o1", "order.created", "x");
        assertTrue(consumer.accept(e));
        assertFalse(consumer.accept(e));
        assertEquals(List.of("evt-1"), handled);
        assertEquals(1, consumer.duplicatesSkipped());
    }

    @Test
    void consumerFailureAllowsRedelivery() {
        boolean[] fail = {true};
        IdempotentConsumer consumer = new IdempotentConsumer(e -> {
            if (fail[0]) {
                fail[0] = false;
                throw new IllegalStateException("db busy");
            }
        });
        OutboxEvent e = new OutboxEvent("evt-1", "o1", "order.created", "x");
        assertThrows(IllegalStateException.class, () -> consumer.accept(e));
        assertTrue(consumer.accept(e));
    }
}
