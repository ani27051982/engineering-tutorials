package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import microservices.apicomposition.ApiComposer;
import microservices.backendforfrontend.CatalogService;
import microservices.backendforfrontend.MobileBff;
import microservices.backendforfrontend.Product;
import microservices.pubsub.PubSubBroker;
import microservices.servicediscovery.DiscoveryClient;
import microservices.servicediscovery.ServiceRegistry;
import microservices.servicediscovery.UnknownInstanceException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bugs in the communication patterns that are easy to reintroduce. Each name
 * says which bug.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CommunicationNamedBugRegressionTest {

    @Test
    void roundRobinIndexStaysInRangeAfterAnInstanceExpires() {
        // Bug: keeping a raw index into the old list threw IndexOutOfBoundsException once it shrank.
        AtomicLong now = new AtomicLong();
        ServiceRegistry registry = new ServiceRegistry(1000, now::get);
        DiscoveryClient client = new DiscoveryClient(registry);
        for (int i = 0; i < 3; i++) {
            registry.register("orders", "o-" + i, "addr-" + i);
        }
        client.nextInstance("orders");
        client.nextInstance("orders");
        now.set(500);
        registry.heartbeat("orders", "o-0");
        now.set(1000); // o-1 and o-2 expire
        assertEquals("addr-0", client.nextInstance("orders").address());
    }

    @Test
    void heartbeatDoesNotReviveAnExpiredInstance() {
        // Bug: heartbeat refreshed an instance that callers had already been told was gone.
        AtomicLong now = new AtomicLong();
        ServiceRegistry registry = new ServiceRegistry(100, now::get);
        registry.register("users", "u-1", "a");
        now.set(100);
        assertThrows(UnknownInstanceException.class, () -> registry.heartbeat("users", "u-1"));
    }

    @Test
    void composerCallsLaterPartsAfterAnEarlierPartFails() {
        // Bug: returning at the first exception skipped calls a parallel fan-out would have made.
        List<String> called = new ArrayList<>();
        ApiComposer composer = new ApiComposer()
                .addPart("a", false, () -> {
                    called.add("a");
                    throw new IllegalStateException("a down");
                })
                .addPart("b", true, () -> {
                    called.add("b");
                    return 2;
                });
        assertEquals(Map.of("b", 2), composer.compose().values());
        assertEquals(List.of("a", "b"), called);
    }

    @Test
    void mobileNextPageIsNullWhenTheLastPageIsExactlyFull() {
        // Bug: "items.size() == pageSize" was read as "there is more", pointing to an empty page.
        List<Product> products = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            products.add(new Product("p" + i, "n", "d", 1, "u", "c", 1, 1));
        }
        assertNull(new MobileBff(new CatalogService(products), 2).productList(2).nextPage());
    }

    @Test
    void ackInOneSubscriptionDoesNotRemoveTheOtherCopy() {
        // Bug: subscriptions shared one queue entry, so the first ack deleted everyone's copy.
        PubSubBroker broker = new PubSubBroker(1000, () -> 0);
        broker.subscribe("a", "t");
        broker.subscribe("b", "t");
        broker.publish("t", "x");
        broker.poll("a", 1);
        broker.ack("a", "m1");
        assertEquals(1, broker.poll("b", 1).get(0).attempt());
    }

    @Test
    void wildcardDoesNotMatchExtraSegments() {
        // Bug: a prefix test (topic.startsWith("orders.")) let "orders.*" match "orders.created.eu".
        PubSubBroker broker = new PubSubBroker(1000, () -> 0);
        broker.subscribe("s", "orders.*");
        broker.publish("orders.created.eu", "x");
        assertTrue(broker.poll("s", 10).isEmpty());
    }
}
