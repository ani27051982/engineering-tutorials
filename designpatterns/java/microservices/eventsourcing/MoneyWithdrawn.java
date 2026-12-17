package microservices.eventsourcing;

/**
 * Money went out.
 *
 * @param amountCents amount in cents
 */
public record MoneyWithdrawn(long amountCents) implements AccountEvent {
}
