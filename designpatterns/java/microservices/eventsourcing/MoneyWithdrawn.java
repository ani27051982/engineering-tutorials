package microservices.eventsourcing;

/**
 * Money went out.
 *
 * @param amountCents amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record MoneyWithdrawn(long amountCents) implements AccountEvent {
}
