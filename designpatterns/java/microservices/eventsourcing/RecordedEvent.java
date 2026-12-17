package microservices.eventsourcing;

/**
 * An event as stored.
 *
 * @param streamId stream it belongs to
 * @param version 1-based version within the stream
 * @param position 1-based position across all streams
 * @param event the event itself
 * @param <E> event type
 *
 * @author Animesh Kumar Dubey
 */
public record RecordedEvent<E>(String streamId, long version, long position, E event) {

    /**
     * The event's type name, for example {@code MoneyDeposited}.
     *
     * @return the simple class name
     */
    public String type() {
        return event.getClass().getSimpleName();
    }
}
