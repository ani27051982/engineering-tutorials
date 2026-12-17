package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.observer.EventBus;
import java.util.ArrayList;
import java.util.List;
import microservices.outbox.IdempotentConsumer;
import microservices.outbox.OrderRecord;
import microservices.outbox.OrderStore;
import microservices.outbox.OutboxEvent;
import microservices.outbox.OutboxRelay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Outbox relay -&gt; observer EventBus -&gt; idempotent consumer: each event
 * processed exactly once.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OutboxToEventBusTest {

    private final OrderStore store = new OrderStore();
    private final EventBus<OutboxEvent> bus = new EventBus<>();
    private final List<String> billed = new ArrayList<>();
    private IdempotentConsumer billing;

    @BeforeEach
    void setUp() {
        billing = new IdempotentConsumer(e -> billed.add(e.aggregateId()));
        bus.subscribe((topic, event) -> billing.accept(event), "order.created");
        store.saveOrder(new OrderRecord("o1", "ann", 100));
        store.saveOrder(new OrderRecord("o2", "bob", 200));
    }

    @Test
    void relayRunningTwiceDeliversEachEventOnce() {
        OutboxRelay relay = new OutboxRelay(store, e -> bus.publish(e.type(), e));
        assertEquals(2, relay.runOnce());
        assertEquals(0, relay.runOnce());
        assertEquals(List.of("o1", "o2"), billed);
    }

    @Test
    void publishFailureIsRetriedOnTheNextRun() {
        boolean[] brokerDown = {true};
        OutboxRelay relay = new OutboxRelay(store, e -> {
            if (brokerDown[0]) {
                brokerDown[0] = false;
                throw new IllegalStateException("broker unavailable");
            }
            bus.publish(e.type(), e);
        });
        assertEquals(0, relay.runOnce());
        assertTrue(billed.isEmpty());
        assertEquals(2, relay.runOnce());
        assertEquals(List.of("o1", "o2"), billed);
    }

    @Test
    void lostAcknowledgementCausesRedeliveryThatTheConsumerIgnores() {
        // The broker delivers the event but the ack is lost: the relay sees an error, leaves the
        // event pending and publishes it again next run. Classic at-least-once duplicate.
        boolean[] loseAck = {true};
        OutboxRelay relay = new OutboxRelay(store, e -> {
            bus.publish(e.type(), e);
            if (loseAck[0]) {
                loseAck[0] = false;
                throw new IllegalStateException("ack timeout");
            }
        });
        relay.runOnce();
        relay.runOnce();
        assertEquals(List.of("o1", "o2"), billed);
        assertEquals(1, billing.duplicatesSkipped());
        assertTrue(store.pendingEvents().isEmpty());
    }
}
