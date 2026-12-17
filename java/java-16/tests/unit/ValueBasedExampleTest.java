package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.valuebased.ValueBasedExample;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ValueBasedExample}: wrapper constructors are deprecated for removal,
 * boxed values compare with equals, and a dedicated lock object keeps the counter correct.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ValueBasedExampleTest {

    @Test
    void wrapperConstructorsDeprecatedForRemoval() {
        assertEquals("forRemoval=true, since=9", ValueBasedExample.constructorDeprecation(Integer.class, int.class));
        assertEquals("forRemoval=true, since=9", ValueBasedExample.constructorDeprecation(Long.class, long.class));
        assertEquals("forRemoval=true, since=9", ValueBasedExample.constructorDeprecation(Character.class, char.class));
    }

    @Test
    void missingConstructorIsReported() {
        assertEquals("constructor removed", ValueBasedExample.constructorDeprecation(Integer.class, String[].class));
    }

    @Test
    void equalsNotIdentity() {
        assertTrue(ValueBasedExample.boxedEquals(100_000, 100_000));
        assertTrue(!ValueBasedExample.boxedEquals(1, 2));
    }

    @Test
    void counterIsThreadSafe() throws InterruptedException {
        ValueBasedExample.Counter counter = new ValueBasedExample.Counter();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (int i = 0; i < 1000; i++) {
            pool.submit(counter::increment);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(1001, counter.increment());
    }

    @Test
    void examplesListed() {
        assertEquals(4, ValueBasedExample.examples().size());
    }
}
