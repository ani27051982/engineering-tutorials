package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tutorials.java20.preview.virtualthreads.VirtualThreads;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VirtualThreads} (JEP 436, second preview in Java 20).
 * Needs JDK 20 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VirtualThreadsTest {

    @Test
    void virtualThreadsAreDaemonsAndKnowTheyAreVirtual() throws Exception {
        assertEquals("vt-lesson virtual=true daemon=true", VirtualThreads.describeVirtualThread());
    }

    @Test
    void tenThousandBlockingCallsFinishQuickly() {
        // One virtual thread per call: 10,000 x 100 ms overlap instead of queueing.
        int completed = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> VirtualThreads.fanOut(10_000, Duration.ofMillis(100)));
        assertEquals(10_000, completed);
    }

    @Test
    void zeroRequestsIsFine() throws Exception {
        assertEquals(0, VirtualThreads.fanOut(0, Duration.ofMillis(1)));
    }

    @Test
    void threadPerTaskExecutorUsesTheFactoryNames() throws Exception {
        assertEquals(List.of("crawler-0", "crawler-1", "crawler-2"), VirtualThreads.namedWorkers(3));
    }

    @Test
    void reentrantLockKeepsTheCounterExact() throws Exception {
        assertEquals(100_000, VirtualThreads.lockedCounter(100, 1000));
    }

    @Test
    void everyTaskRunsOnAVirtualThread() throws Exception {
        assertEquals(50, VirtualThreads.tasksOnVirtualThreads(50));
    }

    @Test
    void virtualThreadsCannotBeMadeNonDaemon() {
        // Error path: virtual threads are always daemon threads.
        Thread thread = Thread.ofVirtual().unstarted(() -> { });
        assertThrows(IllegalArgumentException.class, () -> thread.setDaemon(false));
    }
}
