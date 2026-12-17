package microservices.eventsourcing;

/**
 * No more commands are accepted.
 *
 * @author Animesh Kumar Dubey
 */
public record AccountClosed() implements AccountEvent {
}
