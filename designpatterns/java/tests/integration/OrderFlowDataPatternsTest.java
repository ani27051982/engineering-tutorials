package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import microservices.cqrs.CatalogProjector;
import microservices.cqrs.CatalogWriteModel;
import microservices.cqrs.ProductListView;
import microservices.cqrs.ProductRow;
import microservices.databaseperservice.CreditLimitExceededException;
import microservices.databaseperservice.CustomerService;
import microservices.databaseperservice.OrderService;
import microservices.deadletterqueue.DeadLetter;
import microservices.deadletterqueue.DeadLetterQueue;
import microservices.deadletterqueue.Delivery;
import microservices.deadletterqueue.Outcome;
import microservices.deadletterqueue.RetryingConsumer;
import microservices.deadletterqueue.WorkQueue;
import microservices.eventsourcing.ConcurrencyConflictException;
import microservices.eventsourcing.EventStore;
import microservices.eventsourcing.RecordedEvent;
import microservices.idempotentconsumer.ConsumerTransaction;
import microservices.idempotentconsumer.IdempotentMessageConsumer;
import microservices.idempotentconsumer.Message;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Database per service -&gt; event-sourced store -&gt; work queue with a dead letter queue -&gt;
 * idempotent consumer -&gt; CQRS read model.
 *
 * <p>The order service checks credit through the customer service's API and each accepted order
 * is recorded as an {@code OrderPlaced} event. A relay publishes the store's events at least once
 * (one of them twice). Billing is an idempotent consumer whose handler also takes the item out of
 * the catalogue's write model; the read model shows the stock change only after projection. An
 * order for an unknown product is a poison message: it ends in the DLQ and is redriven once the
 * product exists.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OrderFlowDataPatternsTest {

    /** The order service's event, kept in the event store. */
    record OrderPlaced(String orderId, String customerId, long amountCents, String sku) {
    }

    /** Every service of the flow, wired together in memory. */
    static final class Shop {
        final CustomerService customers = new CustomerService();
        final OrderService orders = new OrderService(customers);
        final EventStore<OrderPlaced> events = new EventStore<>();
        final CatalogWriteModel catalog = new CatalogWriteModel();
        final ProductListView view = new ProductListView();
        final CatalogProjector projector = new CatalogProjector(catalog, view);
        final IdempotentMessageConsumer billing = new IdempotentMessageConsumer(this::billAndPick, () -> 0L, 60_000);
        final WorkQueue queue = new WorkQueue();
        final DeadLetterQueue dlq = new DeadLetterQueue();
        final RetryingConsumer consumer = new RetryingConsumer(queue, dlq,
                m -> billing.handle(new Message(m.messageId(), m.body())), 2);
        long relayed;

        Shop() {
            customers.registerCustomer("c1", 10_000);
            customers.registerCustomer("c2", 3_000);
            catalog.createProduct("sku-1", "Mug", "kitchen", 1200);
            catalog.adjustStock("sku-1", 2);
            catalog.createProduct("sku-2", "Lamp", "living", 4000);
            catalog.adjustStock("sku-2", 1);
            projector.project();
        }

        void place(String orderId, String customerId, long amountCents, String sku) {
            orders.placeOrder(orderId, customerId, amountCents);
            events.append("order-" + orderId, 0, List.of(new OrderPlaced(orderId, customerId, amountCents, sku)));
        }

        void relay(boolean duplicateFirst) {
            boolean first = true;
            for (RecordedEvent<OrderPlaced> recorded : events.readAll(relayed)) {
                OrderPlaced e = recorded.event();
                String body = e.customerId() + ":" + e.amountCents() + ":" + e.sku();
                String messageId = recorded.streamId() + "@" + recorded.version();
                queue.publish(messageId, body);
                if (duplicateFirst && first) {
                    queue.publish(messageId, body); // the broker redelivers: at least once
                }
                first = false;
                relayed = recorded.position();
            }
        }

        void billAndPick(Message message, ConsumerTransaction tx) {
            String[] parts = message.body().split(":");
            tx.put(parts[0], tx.get(parts[0]) + Long.parseLong(parts[1]));
            // Last write of the handler: an unknown product throws here and the billing write
            // above is rolled back with it.
            catalog.adjustStock(parts[2], -1);
        }
    }

    private static List<Boolean> inStock(ProductListView view, String category) {
        return view.listCategory(category).stream().map(ProductRow::inStock).toList();
    }

    @Test
    void ordersFlowThroughEveryPattern() {
        Shop shop = new Shop();
        shop.place("o1", "c1", 1200, "sku-1");
        assertThrows(CreditLimitExceededException.class, () -> shop.place("o2", "c2", 4000, "sku-2"));
        shop.place("o3", "c1", 4000, "sku-2");
        shop.place("o4", "c1", 1200, "sku-404"); // credit is fine, the product does not exist
        assertEquals(0, shop.events.version("order-o2"));
        assertEquals(3600, shop.customers.availableCredit("c1"));

        // A retried request cannot record the same order twice: the stream moved on.
        assertThrows(ConcurrencyConflictException.class, () -> shop.events.append("order-o1", 0,
                List.of(new OrderPlaced("o1", "c1", 1200, "sku-1"))));

        shop.relay(true);
        assertEquals(List.of(
                new Delivery("order-o1@1", Outcome.ACKED, 1),
                new Delivery("order-o1@1", Outcome.ACKED, 1), // acknowledged, but skipped by billing
                new Delivery("order-o3@1", Outcome.ACKED, 1),
                new Delivery("order-o4@1", Outcome.RETRIED, 1),
                new Delivery("order-o4@1", Outcome.DEAD_LETTERED, 2)), shop.consumer.drain());
        assertEquals(5200, shop.billing.value("c1"));
        assertEquals(1, shop.billing.duplicates());
        DeadLetter dead = shop.dlq.entries().get(0);
        assertEquals(1, shop.dlq.size());
        assertEquals("order-o4@1", dead.messageId());
        assertEquals(2, dead.attempts());
        assertTrue(dead.reason().contains("sku-404"));

        // Eventually consistent: the view still shows the old stock until the projection runs.
        assertEquals(List.of(true), inStock(shop.view, "living"));
        assertEquals(2, shop.projector.lag());
        shop.projector.project();
        assertEquals(List.of(false), inStock(shop.view, "living"));
        assertEquals(List.of(true), inStock(shop.view, "kitchen"));

        // Fix the cause, then redrive the dead letter.
        shop.catalog.createProduct("sku-404", "Kettle", "kitchen", 1200);
        shop.catalog.adjustStock("sku-404", 5);
        assertEquals(1, shop.dlq.redrive(shop.queue));
        assertEquals(List.of(Outcome.ACKED), shop.consumer.drain().stream().map(Delivery::outcome).toList());
        assertEquals(6400, shop.billing.value("c1"));
        shop.projector.project();
        assertEquals(List.of("sku-1", "sku-404"),
                shop.view.listCategory("kitchen").stream().map(ProductRow::sku).toList());
    }

    @Test
    void relayingTwicePublishesNothingNew() {
        Shop shop = new Shop();
        shop.place("o1", "c1", 1200, "sku-1");
        shop.relay(false);
        shop.relay(false);
        assertEquals(1, shop.queue.depth());
    }
}
