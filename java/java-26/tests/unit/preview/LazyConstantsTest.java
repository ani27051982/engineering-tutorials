package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.preview.lazyconstants.LazyConstantsExample;
import com.tutorials.java26.preview.lazyconstants.LazyConstantsExample.Service;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link LazyConstantsExample} (JEP 526, PREVIEW in Java 26): laziness, "at most
 * once" (also under contention), the non-triggering accessors, failure and null handling, and
 * the lazy {@code List}/{@code Map} factories.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LazyConstantsTest {

    @Test
    void nothingIsComputedUntilFirstUse() {
        Service service = new Service();
        assertFalse(service.loaded());
        assertEquals(0, service.loads());
    }

    @Test
    void orElseNeverTriggersTheComputation() {
        Service service = new Service();
        assertNull(service.configOrElse(null));
        assertEquals(0, service.loads());
        service.config();
        assertEquals(new LazyConstantsExample.Config("production", 8), service.configOrElse(null));
    }

    @Test
    void computedOnceAndTheSameObjectIsReturned() {
        Service service = new Service();
        assertSame(service.config(), service.config());
        assertTrue(service.loaded());
        assertEquals(1, service.loads());
    }

    @Test
    void computedAtMostOnceEvenUnderContention() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        LazyConstant<String> constant = LazyConstant.of(() -> {
            runs.incrementAndGet();
            return "value";
        });
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                constant.get();
            }));
        }
        go.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(1, runs.get());
    }

    @Test
    void aFailingSupplierIsRetriedOnTheNextGet() {
        assertEquals("IllegalStateException(config server not ready), initialized=false; then loaded on attempt 2",
                LazyConstantsExample.failureIsRetried());
    }

    @Test
    void nullIsNotAValidValue() {
        assertEquals("NullPointerException", LazyConstantsExample.nullIsRejected());
    }

    @Test
    void lazyListComputesOnlyTheElementsRead() {
        AtomicInteger computed = new AtomicInteger();
        List<Integer> squares = LazyConstantsExample.lazySquares(100, computed);
        assertEquals(100, squares.size()); // size() does not compute anything
        assertEquals(0, computed.get());
        assertEquals(81, squares.get(9));
        assertEquals(81, squares.get(9));
        assertEquals(1, computed.get());
    }

    @Test
    void lazyListIsUnmodifiable() {
        List<Integer> squares = LazyConstantsExample.lazySquares(3, new AtomicInteger());
        assertThrows(UnsupportedOperationException.class, () -> squares.set(0, 1));
        assertThrows(UnsupportedOperationException.class, () -> squares.add(1));
    }

    @Test
    void lazyListRejectsNegativeSize() {
        assertThrows(IllegalArgumentException.class, () -> LazyConstantsExample.lazySquares(-1, new AtomicInteger()));
    }

    @Test
    void lazyMapComputesPerKeyAndKnowsOnlyItsKeys() {
        AtomicInteger computed = new AtomicInteger();
        Map<String, String> greetings = LazyConstantsExample.lazyGreetings(computed);
        assertEquals("Hallo", greetings.get("de"));
        assertEquals("Hallo", greetings.get("de"));
        assertEquals(1, computed.get());
        assertEquals("Hello", greetings.get("en"));
        assertEquals("Bonjour", greetings.get("fr"));
        assertEquals(3, computed.get());
        assertNull(greetings.get("it"));
        assertEquals(3, greetings.size());
        assertThrows(UnsupportedOperationException.class, () -> greetings.put("it", "Ciao"));
    }
}
