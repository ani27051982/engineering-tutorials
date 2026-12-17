package microservices.pubsub;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Publish-Subscribe through a broker: asynchronous, buffered fan-out between services.
 *
 * <p>Compare with the in-process observer ({@code behavioral.observer.EventBus}): there,
 * {@code publish} calls every subscriber synchronously, a slow subscriber slows the publisher, and
 * a subscriber that is down misses the event. Here the broker sits in between:
 * <ul>
 *   <li>each <b>subscription</b> has a pattern and <b>its own queue</b>; {@link #publish} copies
 *       the message into every matching queue (fan-out) and returns at once;</li>
 *   <li>consumers <b>pull</b> with {@link #poll} when they are ready and <b>acknowledge</b> with
 *       {@link #ack} when they are done;</li>
 *   <li>a polled message is invisible for the visibility timeout; if it is not acknowledged by
 *       then it is <b>delivered again</b> with {@code attempt} one higher. Delivery is at least
 *       once, so consumers must be idempotent (see the outbox lesson).</li>
 * </ul>
 * Patterns are dot-separated and {@code *} matches exactly one segment. Behaviour matches
 * {@code pubsub.json}. Thread safety: every method is {@code synchronized}.
 *
 * @author Animesh Kumar Dubey
 */
public final class PubSubBroker {

    /** A message copy inside one subscription's queue. */
    private static final class Entry {
        private final String id;
        private final String topic;
        private final String payload;
        private int attempts;
        private long visibleAt = Long.MIN_VALUE; // visible now; after a poll: poll time + timeout

        Entry(String id, String topic, String payload) {
            this.id = id;
            this.topic = topic;
            this.payload = payload;
        }
    }

    private record Subscription(String pattern, List<Entry> queue) {
    }

    private final long visibilityTimeoutMillis;
    private final LongSupplier clock;
    private final Map<String, Subscription> subscriptions = new LinkedHashMap<>();
    private long nextId;

    /**
     * Creates an empty broker.
     *
     * @param visibilityTimeoutMillis how long a polled message stays invisible, at least 1
     * @param clock current time in milliseconds
     * @throws IllegalArgumentException for a timeout below 1 or a null clock
     */
    public PubSubBroker(long visibilityTimeoutMillis, LongSupplier clock) {
        if (visibilityTimeoutMillis < 1 || clock == null) {
            throw new IllegalArgumentException("visibilityTimeoutMillis >= 1 and a clock are required");
        }
        this.visibilityTimeoutMillis = visibilityTimeoutMillis;
        this.clock = clock;
    }

    /**
     * Whether a pattern matches a topic: {@code *} matches exactly one segment, every other segment
     * must be equal. Comparing segment counts first stops {@code orders.*} from matching
     * {@code orders} or {@code orders.created.eu}.
     *
     * @param pattern subscription pattern
     * @param topic published topic
     * @return true on a match
     */
    public static boolean topicMatches(String pattern, String topic) {
        String[] p = pattern.split("\\.", -1);
        String[] t = topic.split("\\.", -1);
        if (p.length != t.length) {
            return false;
        }
        for (int i = 0; i < p.length; i++) {
            if (!p[i].equals("*") && !p[i].equals(t[i])) {
                return false;
            }
        }
        return true;
    }

    private static void validate(String name, boolean allowWildcard) {
        if (name == null) {
            throw new InvalidTopicException("name must not be null");
        }
        // limit -1 keeps trailing empty strings, so "orders." is rejected too.
        for (String segment : name.split("\\.", -1)) {
            if (segment.isEmpty()) {
                throw new InvalidTopicException("empty segment in '" + name + "'");
            }
            // "orders.cr*" is rejected rather than read as a prefix match: a wildcard that silently
            // means something else is worse than an error.
            if (segment.contains("*") && (!allowWildcard || !segment.equals("*"))) {
                throw new InvalidTopicException("invalid wildcard in '" + name + "'");
            }
        }
    }

    private Subscription get(String subscription) {
        Subscription sub = subscriptions.get(subscription);
        if (sub == null) {
            throw new UnknownSubscriptionException("unknown subscription '" + subscription + "'");
        }
        return sub;
    }

    /**
     * Creates a subscription. Only messages published from now on reach it.
     *
     * @param subscription unique name
     * @param pattern topic pattern, may use {@code *} segments
     * @throws InvalidTopicException for an invalid pattern
     * @throws DuplicateSubscriptionException if the name is taken
     * @throws IllegalArgumentException for a blank name
     */
    public synchronized void subscribe(String subscription, String pattern) {
        if (subscription == null || subscription.isBlank()) {
            throw new IllegalArgumentException("subscription name must not be blank");
        }
        validate(pattern, true);
        if (subscriptions.containsKey(subscription)) {
            throw new DuplicateSubscriptionException("subscription '" + subscription + "' exists");
        }
        subscriptions.put(subscription, new Subscription(pattern, new ArrayList<>()));
    }

    /**
     * Deletes a subscription and its queue.
     *
     * @param subscription name
     * @return false if it did not exist
     */
    public synchronized boolean unsubscribe(String subscription) {
        return subscriptions.remove(subscription) != null;
    }

    /**
     * Copies the message into every matching subscription's queue. With no match the message is
     * dropped: this broker keeps no history for late subscribers.
     *
     * @param topic concrete topic (no {@code *})
     * @param payload message body
     * @return the message id
     * @throws InvalidTopicException for an empty segment or a {@code *}
     */
    public synchronized String publish(String topic, String payload) {
        validate(topic, false);
        String id = "m" + (++nextId);
        for (Subscription sub : subscriptions.values()) {
            if (topicMatches(sub.pattern(), topic)) {
                // A separate entry per queue: acking in one subscription must not touch another's copy.
                sub.queue().add(new Entry(id, topic, payload));
            }
        }
        return id;
    }

    /**
     * Receives up to {@code maxMessages} visible messages, oldest first. Each becomes invisible for
     * the visibility timeout. A message whose timeout has passed (at exactly the timeout, too) is
     * visible again and, being older, comes before newer messages.
     *
     * @param subscription name
     * @param maxMessages at least 1
     * @return the delivered messages, possibly none
     * @throws IllegalArgumentException if {@code maxMessages < 1}
     * @throws UnknownSubscriptionException if the subscription does not exist
     */
    public synchronized List<Message> poll(String subscription, int maxMessages) {
        if (maxMessages < 1) {
            throw new IllegalArgumentException("maxMessages must be >= 1");
        }
        Subscription sub = get(subscription);
        long now = clock.getAsLong();
        List<Message> out = new ArrayList<>();
        for (Entry e : sub.queue()) {
            if (out.size() == maxMessages) {
                break;
            }
            if (e.visibleAt <= now) {
                e.attempts++;
                e.visibleAt = now + visibilityTimeoutMillis;
                out.add(new Message(e.id, e.topic, e.payload, e.attempts));
            }
        }
        return out;
    }

    /**
     * Confirms processing; the message leaves the queue for good.
     *
     * @param subscription name
     * @param messageId id from {@link Message#id()}
     * @return true if the message had been delivered and was still queued; false for an unknown,
     *     already acknowledged or never delivered message
     * @throws UnknownSubscriptionException if the subscription does not exist
     */
    public synchronized boolean ack(String subscription, String messageId) {
        for (Iterator<Entry> it = get(subscription).queue().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (e.id.equals(messageId) && e.attempts >= 1) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    /**
     * Messages still queued, waiting or in flight.
     *
     * @param subscription name
     * @return the count
     * @throws UnknownSubscriptionException if the subscription does not exist
     */
    public synchronized int pendingCount(String subscription) {
        return get(subscription).queue().size();
    }

    /**
     * Runnable demo of the Publish-Subscribe lesson on a fake clock: each subscription gets its own
     * copy of every matching message (exact topics and {@code *} wildcards), a polled message that
     * is not acknowledged within the visibility timeout is redelivered with a higher attempt
     * number, and an ack removes it for that subscription only. Invalid topics are rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.pubsub.PubSubBroker}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Publish-Subscribe: PubSubBroker ==");
        AtomicLong now = new AtomicLong();
        PubSubBroker broker = new PubSubBroker(1_000, now::get);
        broker.subscribe("billing", "orders.*");
        broker.subscribe("email", "orders.created");
        System.out.println("subscribe billing -> orders.*, email -> orders.created");
        String first = broker.publish("orders.created", "o-1");
        broker.publish("orders.cancelled", "o-2");
        System.out.println("publish orders.created o-1 (" + first + "), orders.cancelled o-2 -> pending billing="
                + broker.pendingCount("billing") + ", email=" + broker.pendingCount("email"));
        System.out.println("topicMatches(orders.*, orders.created.eu) -> " + topicMatches("orders.*", "orders.created.eu")
                + " (* is exactly one segment)");
        List<Message> polled = broker.poll("billing", 10);
        System.out.println("billing poll -> " + polled);
        broker.ack("billing", polled.get(1).id());
        // o-1 was polled but never acked: once the visibility timeout passes it comes back.
        now.set(1_000);
        System.out.println("ack o-2 only, t=1000 -> billing poll " + broker.poll("billing", 10));
        System.out.println("billing ack(" + first + ") -> " + broker.ack("billing", first) + ", pending billing="
                + broker.pendingCount("billing") + ", email still " + broker.pendingCount("email"));
        System.out.println("email poll -> " + broker.poll("email", 10));
        System.out.println("unsubscribe(email) -> " + broker.unsubscribe("email") + ", again -> " + broker.unsubscribe("email"));
        try {
            broker.publish("orders..created", "x");
        } catch (InvalidTopicException e) {
            System.out.println("publish(orders..created) -> error: " + e.getMessage());
        }
        try {
            broker.subscribe("billing", "payments.*");
        } catch (DuplicateSubscriptionException e) {
            System.out.println("subscribe(billing) again -> error: " + e.getMessage());
        }
    }
}
