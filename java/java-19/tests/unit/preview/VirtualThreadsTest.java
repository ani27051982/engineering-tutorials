package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tutorials.java19.preview.virtualthreads.VirtualThreads;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VirtualThreads} (JEP 425, preview in Java 19).
 * Needs JDK 19 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VirtualThreadsTest {

    @Test
    void aVirtualThreadKnowsItIsVirtualAndIsAlwaysADaemon() throws Exception {
        assertEquals("lesson-vt virtual=true daemon=true priority=5", VirtualThreads.describeVirtualThread());
    }

    @Test
    void platformThreadsBuiltWithTheNewBuilderAreNotVirtual() throws Exception {
        assertEquals("lesson-pt virtual=false", VirtualThreads.describePlatformThread());
    }

    @Test
    void factoryCountsUpFromTheStartValue() {
        assertEquals(List.of("worker-1", "worker-2", "worker-3"), VirtualThreads.factoryNames(3));
        // Edge case: zero threads asked for, zero names.
        assertTrue(VirtualThreads.factoryNames(0).isEmpty());
    }

    @Test
    void tenThousandBlockingTasksFinishQuickly() {
        // 10,000 x 100 ms would take minutes on a small platform pool; virtual threads overlap them.
        int done = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> VirtualThreads.runBlockingTasks(10_000, Duration.ofMillis(100)));
        assertEquals(10_000, done);
    }

    @Test
    void setDaemonFalseIsRejected() {
        // Error path: virtual threads cannot be non-daemon.
        assertEquals("IllegalArgumentException", VirtualThreads.setDaemonFalse());
    }

    @Test
    void threadLocalValuesDoNotLeakBetweenVirtualThreads() throws Exception {
        assertEquals(List.of("a:alice", "b:null"), VirtualThreads.threadLocalsAreIsolated());
    }

    @Test
    void theMainTestThreadIsNotVirtual() {
        assertFalse(Thread.currentThread().isVirtual());
    }
}
