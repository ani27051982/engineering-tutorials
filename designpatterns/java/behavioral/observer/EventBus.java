package behavioral.observer;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An in-process publish/subscribe hub: the Observer pattern with topics.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>delivery follows subscription order (each topic keeps an ordered list);</li>
 *   <li>subscribing the same subscriber twice to a topic is ignored, so it is not called twice;</li>
 *   <li>unsubscribing an unknown subscriber is a no-op;</li>
 *   <li>a subscriber may subscribe or unsubscribe (itself or others) while an event is being
 *       delivered: {@link CopyOnWriteArrayList} iterates over a snapshot, so delivery of the
 *       current event is unaffected and no {@code ConcurrentModificationException} is thrown.</li>
 * </ul>
 *
 * <p>Delivery is synchronous: {@link #publish} returns after every subscriber ran. A subscriber
 * that throws stops delivery to the ones after it, so subscribers should handle their own errors.
 *
 * @param <E> event type
 *
 * @author Animesh Kumar Dubey
 */
public final class EventBus<E> {

    private final Map<String, CopyOnWriteArrayList<Subscriber<E>>> topics = new ConcurrentHashMap<>();

    /** Creates an empty bus. */
    public EventBus() {
        // no topics yet
    }

    /**
     * Subscribes to a topic. Identity is {@code equals}; for lambdas that means the same object.
     *
     * @param subscriber the observer
     * @param topic topic name
     * @return true if added, false if it was already subscribed
     */
    public boolean subscribe(Subscriber<E> subscriber, String topic) {
        if (subscriber == null) {
            throw new IllegalArgumentException("subscriber must not be null");
        }
        return topics.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).addIfAbsent(subscriber);
    }

    /**
     * Unsubscribes from a topic.
     *
     * @param subscriber the observer
     * @param topic topic name
     * @return true if it was subscribed
     */
    public boolean unsubscribe(Subscriber<E> subscriber, String topic) {
        List<Subscriber<E>> list = topics.get(topic);
        return list != null && list.remove(subscriber);
    }

    /**
     * Delivers an event to every current subscriber of the topic, in subscription order.
     *
     * @param topic topic name
     * @param event the event
     * @return number of subscribers that received it (0 for a topic nobody listens to)
     */
    public int publish(String topic, E event) {
        List<Subscriber<E>> list = topics.get(topic);
        if (list == null) {
            return 0;
        }
        int delivered = 0;
        for (Subscriber<E> s : list) { // snapshot iteration, see class comment
            s.onEvent(topic, event);
            delivered++;
        }
        return delivered;
    }

    /**
     * Number of subscribers on a topic.
     *
     * @param topic topic name
     * @return subscriber count
     */
    public int subscriberCount(String topic) {
        List<Subscriber<E>> list = topics.get(topic);
        return list == null ? 0 : list.size();
    }

    /**
     * Runnable demo of the Observer lesson: subscribers register for topics, a publish reaches only
     * that topic's subscribers in subscription order, a duplicate subscribe is ignored, and an
     * unsubscribed observer stops hearing events. A null subscriber is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.observer.EventBus}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Observer: EventBus ==");
        EventBus<String> bus = new EventBus<>();
        // The publisher only knows the bus and a topic name, never who is listening.
        Subscriber<String> billing = (topic, orderId) -> System.out.println("  billing got " + topic + " " + orderId);
        Subscriber<String> email = (topic, orderId) -> System.out.println("  email got " + topic + " " + orderId);
        System.out.println("subscribe(billing, order.created) -> " + bus.subscribe(billing, "order.created"));
        System.out.println("subscribe(email, order.created) -> " + bus.subscribe(email, "order.created"));
        System.out.println("subscribe(billing, order.created) again -> " + bus.subscribe(billing, "order.created"));
        System.out.println("publish(order.created, o1):");
        System.out.println("  -> delivered to " + bus.publish("order.created", "o1"));
        System.out.println("publish(order.shipped, o1) with no subscribers -> " + bus.publish("order.shipped", "o1"));
        System.out.println("unsubscribe(email) -> " + bus.unsubscribe(email, "order.created")
                + ", again -> " + bus.unsubscribe(email, "order.created"));
        System.out.println("publish(order.created, o2):");
        System.out.println("  -> delivered to " + bus.publish("order.created", "o2")
                + ", subscriberCount = " + bus.subscriberCount("order.created"));
        try {
            bus.subscribe(null, "order.created");
        } catch (IllegalArgumentException e) {
            System.out.println("subscribe(null) -> error: " + e.getMessage());
        }
    }
}
