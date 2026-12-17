package microservices.eventsourcing;

/** Everything that can happen to a bank account. Only these are stored, never the balance. */
public sealed interface AccountEvent permits AccountOpened, MoneyDeposited, MoneyWithdrawn, AccountClosed {
}
