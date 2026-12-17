package microservices.eventsourcing;

/**
 * Everything that can happen to a bank account. Only these are stored, never
 * the balance.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface AccountEvent permits AccountOpened, MoneyDeposited, MoneyWithdrawn, AccountClosed {
}
