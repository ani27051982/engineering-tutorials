package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.queue.QueueStats;
import com.tutorials.messagequeue.queue.ReceivedMessage;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import com.tutorials.messagequeue.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 5: visibility timeout, receive count and the dead letter queue.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VisibilityQueueTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-01-01T00:00:00Z"));
    private final VisibilityQueue dlq = new VisibilityQueue("jobs-dlq", clock, Duration.ofSeconds(30), 0, null);
    private final VisibilityQueue queue = new VisibilityQueue("jobs", clock, Duration.ofSeconds(30), 3, dlq);

    @Test
    void aReceivedMessageIsHiddenUntilItsTimeoutPasses() {
        queue.send("a");
        ReceivedMessage first = queue.receive(1).getFirst();
        assertEquals("jobs-1", first.messageId());
        assertEquals("jobs-1#1", first.receiptHandle());
        assertTrue(queue.receive(1).isEmpty(), "leased to the first consumer");
        assertEquals(new QueueStats(0, 1, 0), queue.stats());
        clock.advance(Duration.ofSeconds(30));
        ReceivedMessage again = queue.receive(1).getFirst();
        assertEquals(2, again.receiveCount());
        assertEquals("jobs-1#2", again.receiptHandle());
    }

    @Test
    void deleteWithTheLatestHandleRemovesTheMessage() {
        queue.send("a");
        ReceivedMessage m = queue.receive(1).getFirst();
        assertTrue(queue.delete(m.receiptHandle()));
        assertFalse(queue.delete(m.receiptHandle()), "already gone");
        clock.advance(Duration.ofMinutes(5));
        assertTrue(queue.receive(10).isEmpty());
    }

    @Test
    void aStaleHandleCannotDelete() {
        queue.send("a");
        ReceivedMessage slow = queue.receive(1).getFirst();
        clock.advance(Duration.ofSeconds(31));
        ReceivedMessage fast = queue.receive(1).getFirst();
        assertFalse(queue.delete(slow.receiptHandle()));
        assertTrue(queue.delete(fast.receiptHandle()));
        assertFalse(queue.delete("garbage"));
        assertFalse(queue.delete(null));
    }

    @Test
    void changeVisibilityExtendsOrReleasesALease() {
        queue.send("a");
        ReceivedMessage m = queue.receive(1).getFirst();
        clock.advance(Duration.ofSeconds(25));
        assertTrue(queue.changeVisibility(m.receiptHandle(), Duration.ofSeconds(60)));
        clock.advance(Duration.ofSeconds(30));
        assertTrue(queue.receive(1).isEmpty(), "still extended");
        assertTrue(queue.changeVisibility(m.receiptHandle(), Duration.ZERO));
        assertEquals(1, queue.receive(1).size(), "released at once");
        assertFalse(queue.changeVisibility(m.receiptHandle(), Duration.ZERO), "old handle");
    }

    @Test
    void afterMaxReceiveCountTheNextReceiveMovesItToTheDeadLetterQueue() {
        queue.send("poison");
        queue.send("fine");
        for (int i = 1; i <= 3; i++) {
            List<ReceivedMessage> got = queue.receive(1);
            assertEquals("poison", got.getFirst().body());
            assertEquals(i, got.getFirst().receiveCount());
            clock.advance(Duration.ofSeconds(30));
        }
        ReceivedMessage next = queue.receive(1).getFirst();
        assertEquals("fine", next.body(), "the poison message was moved out of the way");
        assertEquals(1, queue.stats().movedToDeadLetter());
        ReceivedMessage dead = dlq.receive(1).getFirst();
        assertEquals("jobs-1", dead.messageId());
        assertEquals(1, dead.receiveCount());
    }

    @Test
    void receivesUpToMaxOldestFirst() {
        for (int i = 0; i < 4; i++) {
            queue.send("m" + i);
        }
        assertEquals(List.of("m0", "m1", "m2"), queue.receive(3).stream().map(ReceivedMessage::body).toList());
        assertEquals(List.of("m3"), queue.receive(10).stream().map(ReceivedMessage::body).toList());
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> queue.receive(0));
        assertThrows(IllegalArgumentException.class, () -> queue.receive(11));
        assertThrows(IllegalArgumentException.class, () -> queue.send(null));
        assertThrows(IllegalArgumentException.class, () -> queue.changeVisibility("jobs-1#1", Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> new VisibilityQueue("bad name", clock, Duration.ZERO, 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new VisibilityQueue("q", clock, Duration.ofSeconds(-1), 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new VisibilityQueue("q", clock, Duration.ZERO, 0, dlq));
    }
}
