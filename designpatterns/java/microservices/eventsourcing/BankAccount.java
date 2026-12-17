package microservices.eventsourcing;

import java.util.List;

/**
 * Current state of an account, derived by replaying its events. It is never stored.
 *
 * <p>{@link #replay} applies events without validating them (they already happened). The decision
 * methods ({@link #deposit}, {@link #withdraw}, {@link #close}) check the rules and return the
 * events that should happen; they change nothing, the {@link AccountService} appends them.
 *
 * @param accountId account (and stream) id
 * @param owner account holder, empty before {@code AccountOpened}
 * @param balanceCents balance in cents
 * @param open whether the account is open
 * @param version number of events applied (0 = the account does not exist)
 *
 * @author Animesh Kumar Dubey
 */
public record BankAccount(String accountId, String owner, long balanceCents, boolean open, long version) {

    /**
     * Rebuilds an account from its stream.
     *
     * @param accountId account id
     * @param recorded the stream's events, oldest first
     * @return the state after the last event
     */
    public static BankAccount replay(String accountId, List<RecordedEvent<AccountEvent>> recorded) {
        BankAccount account = new BankAccount(accountId, "", 0, false, 0);
        for (RecordedEvent<AccountEvent> r : recorded) {
            account = account.apply(r.event(), r.version());
        }
        return account;
    }

    private BankAccount apply(AccountEvent event, long newVersion) {
        return switch (event) {
            case AccountOpened e -> new BankAccount(accountId, e.owner(), 0, true, newVersion);
            case MoneyDeposited e -> new BankAccount(accountId, owner, balanceCents + e.amountCents(), open, newVersion);
            case MoneyWithdrawn e -> new BankAccount(accountId, owner, balanceCents - e.amountCents(), open, newVersion);
            case AccountClosed e -> new BankAccount(accountId, owner, balanceCents, false, newVersion);
        };
    }

    /**
     * Decides a deposit.
     *
     * @param amountCents amount in cents
     * @return the events to append
     * @throws AccountException if the account is unknown or closed, or the amount is not positive
     */
    public List<AccountEvent> deposit(long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        return List.of(new MoneyDeposited(amountCents));
    }

    /**
     * Decides a withdrawal; withdrawing the whole balance is allowed, more is not.
     *
     * @param amountCents amount in cents
     * @return the events to append
     * @throws AccountException if the account is unknown or closed, the amount is not positive or
     *     larger than the balance
     */
    public List<AccountEvent> withdraw(long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        if (amountCents > balanceCents) {
            throw new AccountException("insufficient funds: balance " + balanceCents + ", requested " + amountCents);
        }
        return List.of(new MoneyWithdrawn(amountCents));
    }

    /**
     * Decides closing the account.
     *
     * @return the events to append
     * @throws AccountException if the account is unknown or closed, or the balance is not zero
     */
    public List<AccountEvent> close() {
        requireOpen();
        if (balanceCents != 0) {
            throw new AccountException("withdraw the balance before closing");
        }
        return List.of(new AccountClosed());
    }

    private void requireOpen() {
        if (version == 0) {
            throw new AccountException("unknown account " + accountId);
        }
        if (!open) {
            throw new AccountException("account " + accountId + " is closed");
        }
    }

    private static void requirePositive(long amountCents) {
        if (amountCents <= 0) {
            throw new AccountException("amount must be positive");
        }
    }
}
