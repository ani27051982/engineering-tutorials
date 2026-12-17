package unit.microservices.servicediscovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import microservices.servicediscovery.DiscoveryClient;
import microservices.servicediscovery.NoHealthyInstanceException;
import microservices.servicediscovery.ServiceInstance;
import microservices.servicediscovery.ServiceRegistry;
import microservices.servicediscovery.UnknownInstanceException;
import microservices.servicediscovery.UnknownServiceException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for ServiceRegistry.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ServiceRegistryTest {

    private final AtomicLong now = new AtomicLong();
    private final ServiceRegistry registry = new ServiceRegistry(1000, now::get);

    private List<String> ids(String service) {
        return registry.healthyInstances(service).stream().map(ServiceInstance::instanceId).toList();
    }

    private List<String> next(DiscoveryClient client, String service, int times) {
        return java.util.stream.IntStream.range(0, times)
                .mapToObj(i -> client.nextInstance(service).address()).toList();
    }

    @Test
    void healthyInstancesAreSortedByInstanceId() {
        registry.register("orders", "o-2", "10.0.0.2:80");
        registry.register("orders", "o-1", "10.0.0.1:80");
        registry.register("users", "u-1", "10.0.1.1:80");
        assertEquals(List.of("o-1", "o-2"), ids("orders"));
        assertEquals("orders", registry.healthyInstances("orders").get(0).service());
    }

    @Test
    void instanceExpiresExactlyAtTheTtl() {
        registry.register("orders", "o-1", "a");
        now.set(999);
        assertEquals(List.of("o-1"), ids("orders"));
        now.set(1000);
        assertThrows(NoHealthyInstanceException.class, () -> registry.healthyInstances("orders"));
    }

    @Test
    void heartbeatExtendsTheLease() {
        registry.register("orders", "o-1", "a");
        for (int i = 1; i <= 5; i++) {
            now.set(i * 900L);
            registry.heartbeat("orders", "o-1");
        }
        assertEquals(4500, registry.healthyInstances("orders").get(0).lastHeartbeatMillis());
    }

    @Test
    void heartbeatForUnknownOrExpiredInstanceFails() {
        assertThrows(UnknownInstanceException.class, () -> registry.heartbeat("orders", "ghost"));
        registry.register("orders", "o-1", "a");
        now.set(1000);
        assertThrows(UnknownInstanceException.class, () -> registry.heartbeat("orders", "o-1"));
        // The failed heartbeat removed it: the service is now unknown.
        assertThrows(UnknownServiceException.class, () -> registry.healthyInstances("orders"));
    }

    @Test
    void reRegisteringReplacesTheAddressAndRefreshes() {
        registry.register("orders", "o-1", "old");
        now.set(800);
        registry.register("orders", "o-1", "new");
        now.set(1600);
        assertEquals("new", registry.healthyInstances("orders").get(0).address());
    }

    @Test
    void deregisterIsIdempotent() {
        registry.register("orders", "o-1", "a");
        assertTrue(registry.deregister("orders", "o-1"));
        assertFalse(registry.deregister("orders", "o-1"));
        assertThrows(UnknownServiceException.class, () -> registry.healthyInstances("orders"));
    }

    @Test
    void evictExpiredCountsRemovedInstances() {
        registry.register("orders", "o-1", "a");
        registry.register("users", "u-1", "b");
        now.set(500);
        registry.register("orders", "o-2", "c");
        now.set(1000);
        assertEquals(2, registry.evictExpired());
        assertEquals(0, registry.evictExpired());
        assertEquals(List.of("o-2"), ids("orders"));
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> registry.register("", "i", "a"));
        assertThrows(IllegalArgumentException.class, () -> registry.register("s", " ", "a"));
        assertThrows(IllegalArgumentException.class, () -> registry.register("s", "i", null));
        assertThrows(IllegalArgumentException.class, () -> new ServiceRegistry(0, now::get));
    }

    @Test
    void clientRoundRobinsAndSkipsExpiredInstances() {
        DiscoveryClient client = new DiscoveryClient(registry);
        registry.register("orders", "o-1", "a");
        registry.register("orders", "o-2", "b");
        registry.register("orders", "o-3", "c");
        assertEquals(List.of("a", "b", "c", "a"), next(client, "orders", 4));
        now.set(600);
        registry.heartbeat("orders", "o-1");
        registry.heartbeat("orders", "o-3");
        now.set(1000); // o-2 expires; the counter is 4 and 4 % 2 == 0
        assertEquals(List.of("a", "c", "a"), next(client, "orders", 3));
    }

    @Test
    void clientErrorsDoNotAdvanceTheCounter() {
        DiscoveryClient client = new DiscoveryClient(registry);
        assertThrows(UnknownServiceException.class, () -> client.nextInstance("orders"));
        registry.register("orders", "o-1", "a");
        registry.register("orders", "o-2", "b");
        assertEquals("a", client.nextInstance("orders").address());
    }
}
