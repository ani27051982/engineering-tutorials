package unit.microservices.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import microservices.pubsub.DuplicateSubscriptionException;
import microservices.pubsub.InvalidTopicException;
import microservices.pubsub.Message;
import microservices.pubsub.PubSubBroker;
import microservices.pubsub.UnknownSubscriptionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for PubSubBroker.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PubSubBrokerTest {

    private final AtomicLong now = new AtomicLong();
    private final PubSubBroker broker = new PubSubBroker(1000, now::get);

    private static List<String> payloads(List<Message> messages) {
        return messages.stream().map(Message::payload).toList();
    }

    @ParameterizedTest
    @CsvSource({
        "orders.created, orders.created, true",
        "orders.*, orders.created, true",
        "orders.*, orders, false",
        "orders.*, orders.created.eu, false",
        "*.created, payments.created, true",
        "orders.created, orders.cancelled, false",
    })
    void topicMatching(String pattern, String topic, boolean expected) {
        assertEquals(expected, PubSubBroker.topicMatches(pattern, topic));
    }

    @Test
    void eachSubscriptionGetsItsOwnCopy() {
        broker.subscribe("billing", "orders.created");
        broker.subscribe("email", "orders.*");
        assertEquals("m1", broker.publish("orders.created", "o-1"));
        assertEquals(List.of("o-1"), payloads(broker.poll("billing", 5)));
        assertTrue(broker.ack("billing", "m1"));
        assertEquals(0, broker.pendingCount("billing"));
        assertEquals(1, broker.pendingCount("email"));
    }

    @Test
    void messageWithoutSubscribersIsDropped() {
        assertEquals("m1", broker.publish("nobody.listens", "x"));
        broker.subscribe("late", "nobody.listens");
        assertTrue(broker.poll("late", 5).isEmpty());
    }

    @Test
    void unackedMessageComesBackAfterTheVisibilityTimeout() {
        broker.subscribe("s", "t");
        broker.publish("t", "x");
        assertEquals(1, broker.poll("s", 1).get(0).attempt());
        now.set(999);
        assertTrue(broker.poll("s", 1).isEmpty());
        now.set(1000);
        assertEquals(new Message("m1", "t", "x", 2), broker.poll("s", 1).get(0));
    }

    @Test
    void ackOnlyForDeliveredMessages() {
        broker.subscribe("s", "t");
        broker.publish("t", "x");
        assertFalse(broker.ack("s", "m1")); // never delivered
        broker.poll("s", 1);
        assertTrue(broker.ack("s", "m1"));
        assertFalse(broker.ack("s", "m1")); // already acknowledged
        assertFalse(broker.ack("s", "m42"));
    }

    @Test
    void pollTakesOldestFirstAndRespectsMax() {
        broker.subscribe("s", "jobs.*");
        broker.publish("jobs.a", "a");
        broker.publish("jobs.b", "b");
        broker.publish("jobs.c", "c");
        assertEquals(List.of("a", "b"), payloads(broker.poll("s", 2)));
        assertEquals(List.of("c"), payloads(broker.poll("s", 2)));
        assertTrue(broker.poll("s", 2).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "orders.", ".orders", "orders..created", "orders.cr*", "or*ders"})
    void invalidPatternsAreRejected(String pattern) {
        assertThrows(InvalidTopicException.class, () -> broker.subscribe("s", pattern));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "orders.*", "*", "a..b"})
    void invalidTopicsAreRejected(String topic) {
        assertThrows(InvalidTopicException.class, () -> broker.publish(topic, "x"));
    }

    @Test
    void subscriptionErrors() {
        broker.subscribe("s", "t");
        assertThrows(DuplicateSubscriptionException.class, () -> broker.subscribe("s", "u"));
        assertThrows(IllegalArgumentException.class, () -> broker.poll("s", 0));
        assertThrows(UnknownSubscriptionException.class, () -> broker.poll("x", 1));
        assertThrows(UnknownSubscriptionException.class, () -> broker.ack("x", "m1"));
        assertThrows(UnknownSubscriptionException.class, () -> broker.pendingCount("x"));
        assertTrue(broker.unsubscribe("s"));
        assertFalse(broker.unsubscribe("s"));
        assertThrows(IllegalArgumentException.class, () -> new PubSubBroker(0, now::get));
    }
}
