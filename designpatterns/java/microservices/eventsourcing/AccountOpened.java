package microservices.eventsourcing;

/**
 * The account exists from now on.
 *
 * @param owner account holder
 */
public record AccountOpened(String owner) implements AccountEvent {
}
