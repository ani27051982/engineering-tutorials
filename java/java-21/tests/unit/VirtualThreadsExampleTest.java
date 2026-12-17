package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java21.virtualthreads.VirtualThreadsExample;
import java.time.Duration;
import java.util.concurrent.ThreadFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Unit tests for {@link VirtualThreadsExample}: builder, executor, factory naming, locking and
 * the fixed daemon/priority properties of virtual threads.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VirtualThreadsExampleTest {

    /** Thread.ofVirtual().name(..).start(..) gives a named virtual thread, always daemon. */
    @Test
    void builderStartsANamedVirtualDaemonThread() throws Exception {
        assertEquals("virtual=true daemon=true name=greeter", VirtualThreadsExample.runOnNamedVirtualThread());
    }

    /** 10 000 tasks sleeping 100 ms would take minutes on a small pool; virtual threads overlap them. */
    @Test
    @Timeout(20)
    void tenThousandBlockingTasksRunConcurrently() throws Exception {
        long start = System.nanoTime();
        long sum = VirtualThreadsExample.sumWithManyBlockingTasks(10_000, Duration.ofMillis(100));
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        assertEquals(49_995_000L, sum); // 0 + 1 + ... + 9999: every task ran exactly once
        // Generous bound: sequential would be 1000 s; even a 200-thread pool needs 5 s.
        assertTrue(elapsedMillis < 5_000, "took " + elapsedMillis + " ms");
    }

    /** Error path: a task count below 1 is rejected. */
    @Test
    void rejectsNonPositiveTaskCount() {
        assertThrows(IllegalArgumentException.class,
                () -> VirtualThreadsExample.sumWithManyBlockingTasks(0, Duration.ZERO));
    }

    /** A builder-made factory numbers its threads and makes them virtual. */
    @Test
    void factoryNumbersThreadsAndMakesThemVirtual() {
        ThreadFactory factory = VirtualThreadsExample.namedFactory("w-");
        Thread first = factory.newThread(() -> { });
        Thread second = factory.newThread(() -> { });
        assertEquals("w-0", first.getName());
        assertEquals("w-1", second.getName());
        assertTrue(first.isVirtual());
    }

    /** ReentrantLock (instead of synchronized) under many virtual threads loses no update. */
    @Test
    void reentrantLockCountsEveryWorker() throws Exception {
        assertEquals(100, VirtualThreadsExample.incrementUnderReentrantLock(100));
    }

    /** Virtual threads have fixed priority and cannot become non-daemon. */
    @Test
    void virtualThreadsIgnorePriorityAndStayDaemon() {
        assertEquals("priority=5 daemon=true setDaemon(false) -> IllegalArgumentException",
                VirtualThreadsExample.fixedThreadProperties());
    }
}
