package microservices.eventsourcing;

/**
 * Money came in.
 *
 * @param amountCents amount in cents
 */
public record MoneyDeposited(long amountCents) implements AccountEvent {
}
