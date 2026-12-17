package behavioral.observer;

/**
 * An observer: receives events published on topics it subscribed to.
 *
 * @param <E> event type
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Subscriber<E> {

    /**
     * Called once per published event, on the publisher's thread.
     *
     * @param topic topic the event was published on
     * @param event the event
     */
    void onEvent(String topic, E event);
}
