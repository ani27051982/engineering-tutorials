package unit.structural.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.proxy.AccessControlProxy;
import structural.proxy.AccessDeniedException;
import structural.proxy.CachingProxy;
import structural.proxy.DataService;
import structural.proxy.SlowDataService;

/**
 * Unit tests for Proxy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProxyTest {

    private final AtomicLong now = new AtomicLong();
    private SlowDataService backend;
    private CachingProxy cache;

    @BeforeEach
    void setUp() {
        backend = new SlowDataService(Map.of("u1", "Ann", "u2", "Bob"));
        cache = new CachingProxy(backend, 1000, now::get);
    }

    @Test
    void secondReadIsACacheHit() {
        assertEquals("Ann", cache.fetch("u1"));
        assertEquals("Ann", cache.fetch("u1"));
        assertEquals(1, backend.backendCalls());
        assertEquals(1, cache.hits());
        assertEquals(1, cache.misses());
    }

    @Test
    void entryExpiresAfterTtl() {
        cache.fetch("u1");
        now.set(999);
        cache.fetch("u1");
        assertEquals(1, backend.backendCalls());
        now.set(1000); // exactly the TTL: stale
        cache.fetch("u1");
        assertEquals(2, backend.backendCalls());
    }

    @Test
    void staleUntilInvalidated() {
        cache.fetch("u1");
        backend.update("u1", "Annie");
        assertEquals("Ann", cache.fetch("u1"));
        cache.invalidate("u1");
        assertEquals("Annie", cache.fetch("u1"));
    }

    @Test
    void errorsAreNotCached() {
        assertThrows(NoSuchElementException.class, () -> cache.fetch("u9"));
        backend.update("u9", "Zed");
        assertEquals("Zed", cache.fetch("u9"));
    }

    @Test
    void accessControlDeniesBeforeReachingTheBackend() {
        DataService guest = new AccessControlProxy(cache, "guest", Set.of("admin", "staff"));
        assertThrows(AccessDeniedException.class, () -> guest.fetch("u1"));
        assertEquals(0, backend.backendCalls());

        DataService staff = new AccessControlProxy(cache, "staff", Set.of("admin", "staff"));
        assertEquals("Bob", staff.fetch("u2"));
        assertEquals("Bob", staff.fetch("u2"));
        assertEquals(1, backend.backendCalls());
    }

    @Test
    void rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class, () -> new CachingProxy(backend, 0, now::get));
    }
}
