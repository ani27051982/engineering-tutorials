package microservices.eventsourcing;

/**
 * Money came in.
 *
 * @param amountCents amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record MoneyDeposited(long amountCents) implements AccountEvent {
}
