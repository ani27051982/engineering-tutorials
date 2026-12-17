package microservices.eventsourcing;

/**
 * The account exists from now on.
 *
 * @param owner account holder
 *
 * @author Animesh Kumar Dubey
 */
public record AccountOpened(String owner) implements AccountEvent {
}
