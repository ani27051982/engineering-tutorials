package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.threadapis.ThreadApis;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ThreadApis}: Duration-based join and sleep, threadId and their edge cases.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ThreadApisTest {

    @Test
    void joinReturnsTrueWhenTheThreadEndsInTime() throws Exception {
        assertTrue(ThreadApis.finishesWithin(Duration.ZERO, Duration.ofSeconds(10)));
    }

    @Test
    void joinReturnsFalseWhenTheWaitRunsOut() throws Exception {
        assertFalse(ThreadApis.finishesWithin(Duration.ofSeconds(30), Duration.ofMillis(20)));
    }

    @Test
    void joinOfATerminatedThreadIsImmediatelyTrue() throws Exception {
        Thread t = new Thread(() -> { });
        t.start();
        t.join();
        assertTrue(t.join(Duration.ofMillis(1)));
    }

    @Test
    void joinOfAnUnstartedThreadIsRejected() throws Exception {
        assertEquals("IllegalThreadStateException", ThreadApis.joinUnstarted());
    }

    @Test
    void sleepWithZeroOrNegativeDurationReturnsImmediately() throws Exception {
        long start = System.nanoTime();
        Thread.sleep(Duration.ZERO);
        Thread.sleep(Duration.ofSeconds(-10));
        assertTrue(System.nanoTime() - start < Duration.ofSeconds(5).toNanos());
    }

    @Test
    void sleepWithNullDurationThrows() {
        assertThrows(NullPointerException.class, () -> Thread.sleep((Duration) null));
    }

    @Test
    void threadIdMatchesDeprecatedGetId() {
        assertTrue(ThreadApis.idsAgree(new Thread(() -> { })));
        assertTrue(ThreadApis.idsAgree(Thread.currentThread()));
    }

    @Test
    void threadIdsAreUnique() {
        assertFalse(new Thread(() -> { }).threadId() == new Thread(() -> { }).threadId());
    }
}
