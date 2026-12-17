package unit.microservices.deadletterqueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import microservices.deadletterqueue.DeadLetter;
import microservices.deadletterqueue.DeadLetterQueue;
import microservices.deadletterqueue.Delivery;
import microservices.deadletterqueue.Outcome;
import microservices.deadletterqueue.QueueMessage;
import microservices.deadletterqueue.RetryingConsumer;
import microservices.deadletterqueue.WorkQueue;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for DeadLetterQueue.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DeadLetterQueueTest {

    private final WorkQueue queue = new WorkQueue();
    private final DeadLetterQueue dlq = new DeadLetterQueue();

    private static Consumer<QueueMessage> failingOn(String body) {
        return m -> {
            if (m.body().equals(body)) {
                throw new IllegalArgumentException("bad body " + body);
            }
        };
    }

    @Test
    void successIsAcked() {
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, failingOn("bad"), 3);
        queue.publish("m1", "ok");
        assertEquals(Optional.of(new Delivery("m1", Outcome.ACKED, 1)), consumer.processNext());
        assertEquals(Optional.empty(), consumer.processNext());
        assertEquals(List.of("m1"), consumer.acked());
    }

    @Test
    void poisonMessageIsRetriedThenDeadLetteredWithItsReason() {
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, failingOn("bad"), 2);
        queue.publish("m1", "bad");
        assertEquals(List.of(new Delivery("m1", Outcome.RETRIED, 1), new Delivery("m1", Outcome.DEAD_LETTERED, 2)),
                consumer.drain());
        assertEquals(List.of(new DeadLetter("m1", "bad", "bad body bad", 2)), dlq.entries());
        assertEquals(0, queue.depth());
    }

    @Test
    void retriesGoToTheTail() {
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, failingOn("bad"), 3);
        queue.publish("m1", "bad");
        queue.publish("m2", "ok");
        queue.publish("m3", "ok");
        List<Delivery> deliveries = consumer.drain();
        assertEquals(new Delivery("m2", Outcome.ACKED, 1), deliveries.get(1));
        assertEquals(new Delivery("m3", Outcome.ACKED, 1), deliveries.get(2));
        assertEquals(List.of("m2", "m3"), consumer.acked());
    }

    @Test
    void handlerSeesTheCurrentAttempt() {
        List<Integer> seen = new ArrayList<>();
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, m -> {
            seen.add(m.attempts());
            if (m.attempts() < 3) {
                throw new IllegalStateException("not yet");
            }
        }, 3);
        queue.publish("m1", "x");
        consumer.drain();
        assertEquals(List.of(1, 2, 3), seen);
        assertEquals(0, dlq.size());
    }

    @Test
    void redriveGivesAFreshBudget() {
        boolean[] broken = {true};
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, m -> {
            if (broken[0]) {
                throw new IllegalStateException("bug");
            }
        }, 1);
        queue.publish("m1", "a");
        queue.publish("m2", "b");
        consumer.drain();
        assertEquals(2, dlq.size());
        broken[0] = false;
        assertEquals(2, dlq.redrive(queue));
        assertEquals(0, dlq.size());
        assertEquals(List.of(new Delivery("m1", Outcome.ACKED, 1), new Delivery("m2", Outcome.ACKED, 1)),
                consumer.drain());
        assertEquals(0, dlq.redrive(queue));
    }

    @Test
    void duplicatePublishIsDeliveredTwice() {
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, failingOn("bad"), 3);
        queue.publish("m1", "x");
        queue.publish("m1", "x");
        consumer.drain();
        assertEquals(List.of("m1", "m1"), consumer.acked());
    }

    @Test
    void maxAttemptsMustBeAtLeastOne() {
        assertThrows(IllegalArgumentException.class, () -> new RetryingConsumer(queue, dlq, m -> { }, 0));
        assertTrue(queue.take().isEmpty());
    }
}
