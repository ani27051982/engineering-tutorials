package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java8.concurrency.ConcurrencyUpdatesExample;
import com.tutorials.java8.concurrency.ConcurrencyUpdatesExample.Point;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ConcurrencyUpdatesExample}: contention-friendly counters, StampedLock
 * optimistic reads, ConcurrentHashMap lambda methods and atomic lambda updates.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConcurrencyTest {

    @Test
    void longAdderLosesNoIncrements() throws InterruptedException {
        assertEquals(80_000, ConcurrencyUpdatesExample.countWithLongAdder(8, 10_000));
    }

    @Test
    void longAccumulatorWithMax() {
        assertEquals(42, ConcurrencyUpdatesExample.maxWithAccumulator(3, 42, 7));
        assertEquals(Long.MIN_VALUE, ConcurrencyUpdatesExample.maxWithAccumulator()); // identity when empty
    }

    @Test
    void stampedLockOptimisticReadAndInvalidation() {
        Point p = new Point();
        p.move(3, 4);
        assertEquals(5.0, p.distanceFromOrigin(), 1e-9);
        assertEquals("valid before write=true, after write=false", new Point().stampValidity());
    }

    @Test
    void concurrentHashMapMergeIsAtomicPerKey() throws InterruptedException {
        assertEquals(Arrays.asList("a=3", "b=1", "total=4, mappingCount=2"),
                ConcurrencyUpdatesExample.concurrentWordCount(Arrays.asList("a", "b", "a", "a")));
        assertEquals("[x, y]", ConcurrencyUpdatesExample.concurrentSet(Arrays.asList("y", "x", "y")).toString());
    }

    @Test
    void atomicLambdaUpdatesAndThreadLocal() {
        assertEquals("updateAndGet(x*2)=10, accumulateAndGet(7,+)=17, cap at 12=12", ConcurrencyUpdatesExample.atomicLambdas());
        assertEquals("per-thread", ConcurrencyUpdatesExample.threadLocalWithInitial());
    }
}
