package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java10.apiadditions.ManagementAndLockAdditionsExample;
import com.tutorials.java10.jvm.ContainerAwarenessExample;
import java.util.concurrent.locks.StampedLock;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code RuntimeMXBean.getPid()}, the {@link StampedLock} stamp checks and the
 * container-awareness flags of Java 10 as seen through {@code HotSpotDiagnosticMXBean}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmAndManagementTest {

    @Test
    void jmxPidAgreesWithProcessHandle() {
        assertTrue(ManagementAndLockAdditionsExample.jmxPidMatchesProcessHandle());
    }

    @Test
    void stampKindsAreRecognised() {
        assertEquals("optimistic=optimistic, read=read (isLockStamp=true), write=write, failed tryReadLock=none",
                ManagementAndLockAdditionsExample.classifyStamps());
        assertEquals("none", ManagementAndLockAdditionsExample.kindOf(0L));
    }

    @Test
    void optimisticStampIsNotALockStamp() {
        var lock = new StampedLock();
        long stamp = lock.tryOptimisticRead();
        assertTrue(StampedLock.isOptimisticReadStamp(stamp));
        assertTrue(!StampedLock.isLockStamp(stamp)); // nothing to unlock
    }

    @Test
    void newMemoryFlagsHaveTheirDocumentedDefaults() {
        assertEquals("25.0 (DEFAULT)", ContainerAwarenessExample.flag("MaxRAMPercentage"));
        assertEquals("50.0 (DEFAULT)", ContainerAwarenessExample.flag("MinRAMPercentage"));
        assertEquals("1.5625 (DEFAULT)", ContainerAwarenessExample.flag("InitialRAMPercentage"));
        assertEquals("-1 (DEFAULT)", ContainerAwarenessExample.flag("ActiveProcessorCount"));
    }

    @Test
    void unknownFlagIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ContainerAwarenessExample.flag("NoSuchFlagAtAll"));
    }

    @Test
    void processorsIsPositive() {
        assertTrue(ContainerAwarenessExample.processors() >= 1);
    }
}
