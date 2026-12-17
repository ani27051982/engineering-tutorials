package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample.SynchronizedCounter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SynchronizedVirtualThreadsExample} (JEP 491, Java 24): since virtual
 * threads no longer pin their carrier inside {@code synchronized}, the keyword must still give
 * mutual exclusion and the blocking calls inside it must still complete.
 *
 * <p>The timing proof (that blocking threads overlap on one carrier) runs in a child JVM in
 * {@code integration.JvmLaunchIntegrationTest}; here everything stays in-process.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VirtualThreadsTest {

    @Test
    void synchronizedStillGivesMutualExclusion() {
        assertEquals(50_000, SynchronizedVirtualThreadsExample.countWithVirtualThreads(50, 1_000));
    }

    @Test
    void zeroThreadsCountNothing() {
        assertEquals(0, SynchronizedVirtualThreadsExample.countWithVirtualThreads(0, 1_000));
    }

    @Test
    void counterStartsAtZeroAndCountsSingleThreaded() {
        SynchronizedCounter counter = new SynchronizedCounter();
        assertEquals(0, counter.value());
        counter.increment();
        counter.increment();
        assertEquals(2, counter.value());
    }

    @Test
    void sleepingInsideMonitorsFinishes() throws Exception {
        // With the default scheduler (one carrier per core) 8 x 50 ms finishes well under 8 x 50
        // ms serial time on any multi-core machine, but we only assert it finished and took at
        // least one sleep: timing assertions belong in the single-carrier child JVM test.
        long elapsed = SynchronizedVirtualThreadsExample.sleepInsideMonitors(8, 50);
        assertTrue(elapsed >= 50, "each thread sleeps 50 ms, elapsed " + elapsed);
    }
}
