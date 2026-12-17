package unit.microservices.idempotentconsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.idempotentconsumer.ConsumerTransaction;
import microservices.idempotentconsumer.IdempotentMessageConsumer;
import microservices.idempotentconsumer.Message;
import microservices.idempotentconsumer.MessageHandler;
import microservices.idempotentconsumer.RecordFirstConsumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for IdempotentConsumer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IdempotentConsumerTest {

    private final AtomicLong now = new AtomicLong();

    private static void credit(Message message, ConsumerTransaction tx) {
        String[] parts = message.body().split(":");
        tx.put(parts[0], tx.get(parts[0]) + Long.parseLong(parts[1]));
    }

    @Test
    void duplicateIsSkipped() {
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer(IdempotentConsumerTest::credit, now::get, 1000);
        assertTrue(consumer.handle(new Message("m1", "a:5")));
        assertFalse(consumer.handle(new Message("m1", "a:5")));
        assertEquals(5, consumer.value("a"));
        assertEquals(1, consumer.duplicates());
    }

    @Test
    void transactionReadsItsOwnWrites() {
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer((m, tx) -> {
            tx.put("a", tx.get("a") + 1);
            tx.put("a", tx.get("a") + 1);
        }, now::get, 1000);
        consumer.handle(new Message("m1", ""));
        assertEquals(2, consumer.value("a"));
    }

    @Test
    void failureRollsBackAndDoesNotRecordTheId() {
        AtomicInteger calls = new AtomicInteger();
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer((m, tx) -> {
            credit(m, tx);
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("boom");
            }
        }, now::get, 1000);
        assertThrows(IllegalStateException.class, () -> consumer.handle(new Message("m1", "a:5")));
        assertEquals(0, consumer.value("a"));
        assertEquals(0, consumer.remembered());
        assertTrue(consumer.handle(new Message("m1", "a:5")));
        assertEquals(5, consumer.value("a"));
    }

    @Test
    void idsExpireAfterTheRetentionWindow() {
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer(IdempotentConsumerTest::credit, now::get, 100);
        consumer.handle(new Message("m1", "a:1"));
        now.set(99);
        assertFalse(consumer.handle(new Message("m1", "a:1"))); // a duplicate does not refresh the time
        now.set(100);
        assertEquals(0, consumer.remembered());
        assertTrue(consumer.handle(new Message("m1", "a:1"))); // too late: processed again
        assertEquals(2, consumer.value("a"));
    }

    @Test
    void expiryKeepsFreshIds() {
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer(IdempotentConsumerTest::credit, now::get, 100);
        for (int i = 0; i < 5; i++) {
            consumer.handle(new Message("m" + i, "a:1"));
            now.addAndGet(30);
        }
        assertEquals(3, consumer.remembered()); // now = 150: m2 (t=60) is the oldest fresh id
    }

    @Test
    void retentionMustBePositive() {
        MessageHandler noop = (m, tx) -> { };
        assertThrows(IllegalArgumentException.class, () -> new IdempotentMessageConsumer(noop, now::get, 0));
    }

    @Test
    void recordFirstConsumerLosesTheEffect() {
        AtomicInteger calls = new AtomicInteger();
        RecordFirstConsumer buggy = new RecordFirstConsumer((m, tx) -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("boom");
            }
            credit(m, tx);
        });
        assertThrows(IllegalStateException.class, () -> buggy.handle(new Message("m1", "a:5")));
        assertFalse(buggy.handle(new Message("m1", "a:5")));
        assertEquals(0, buggy.value("a"));
    }
}
