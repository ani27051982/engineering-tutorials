package unit.microservices.bulkhead;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import microservices.bulkhead.Admission;
import microservices.bulkhead.Bulkhead;
import microservices.bulkhead.BulkheadFullException;
import microservices.bulkhead.BulkheadRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Bulkhead.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BulkheadTest {

    @Test
    void slotsThenQueueThenRejection() {
        Bulkhead b = new Bulkhead("payments", 2, 1);
        assertEquals(List.of(Admission.ACTIVE, Admission.ACTIVE, Admission.QUEUED, Admission.REJECTED),
                List.of(b.acquire("a"), b.acquire("b"), b.acquire("c"), b.acquire("d")));
        assertEquals(2, b.activeCount());
        assertEquals(1, b.queuedCount());
        assertEquals(1, b.rejectedCount());
        assertTrue(b.isSaturated());
        assertEquals("rejected", Admission.REJECTED.value());
    }

    @Test
    void releasePromotesTheOldestQueuedCall() {
        Bulkhead b = new Bulkhead("payments", 1, 3);
        b.acquire("a");
        b.acquire("b");
        b.acquire("c");
        assertEquals(Optional.of("b"), b.release("a"));
        assertEquals(Optional.of("c"), b.release("b"));
        assertEquals(Optional.empty(), b.release("c"));
        assertEquals(0, b.activeCount());
        assertFalse(b.isSaturated());
    }

    @Test
    void executeRunsInASlotAndAlwaysReleasesIt() {
        Bulkhead b = new Bulkhead("catalog", 1, 0);
        assertEquals(1, (int) b.execute(b::activeCount));
        assertThrows(IllegalStateException.class, () -> b.execute(() -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(0, b.activeCount());
    }

    @Test
    void executeRejectsWhenFullWithoutRunningOrQueueing() {
        Bulkhead b = new Bulkhead("payments", 1, 5);
        b.acquire("slow-call");
        AtomicBoolean ran = new AtomicBoolean();
        BulkheadFullException e = assertThrows(BulkheadFullException.class, () -> b.execute(() -> {
            ran.set(true);
            return 1;
        }));
        assertEquals("payments", e.bulkhead());
        assertEquals(503, e.httpStatus());
        assertFalse(ran.get());
        assertEquals(0, b.queuedCount());
        assertEquals(1, b.rejectedCount());
    }

    @Test
    void registryIsolatesDependencies() {
        BulkheadRegistry registry = new BulkheadRegistry();
        Bulkhead payments = registry.register("payments", 1, 0);
        Bulkhead catalog = registry.register("catalog", 1, 0);
        payments.acquire("p1");
        assertEquals(Admission.REJECTED, payments.acquire("p2"));
        assertEquals(Admission.ACTIVE, catalog.acquire("c1"));
        assertSame(payments, registry.get("payments"));
        assertEquals(List.of("catalog", "payments"), registry.names());
    }

    @Test
    void invalidLimitsDuplicatesAndBadReleasesFail() {
        assertThrows(IllegalArgumentException.class, () -> new Bulkhead("x", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Bulkhead("x", 1, -1));
        Bulkhead b = new Bulkhead("payments", 1, 1);
        b.acquire("a");
        b.acquire("b");
        assertThrows(IllegalArgumentException.class, () -> b.acquire("a"));
        assertThrows(IllegalArgumentException.class, () -> b.acquire("b"));
        assertThrows(IllegalArgumentException.class, () -> b.release("b"));
        assertThrows(IllegalArgumentException.class, () -> b.release("nobody"));
        BulkheadRegistry registry = new BulkheadRegistry();
        registry.register("payments", 1, 0);
        assertThrows(IllegalArgumentException.class, () -> registry.register("payments", 2, 0));
        assertThrows(IllegalArgumentException.class, () -> registry.get("shipping"));
    }
}
