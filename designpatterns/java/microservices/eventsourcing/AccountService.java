package microservices.eventsourcing;

import java.util.List;

/**
 * Load, decide, append: the application service around {@link BankAccount}. One stream per
 * account, named by the account id.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountService {

    private final EventStore<AccountEvent> store;

    /**
     * Creates the service.
     *
     * @param store where the account streams live
     */
    public AccountService(EventStore<AccountEvent> store) {
        this.store = store;
    }

    /**
     * Replays an account (an unknown account has version 0).
     *
     * @param accountId account id
     * @return current state
     */
    public BankAccount load(String accountId) {
        return BankAccount.replay(accountId, store.readStream(accountId));
    }

    /**
     * Starts a new stream.
     *
     * @param accountId account id
     * @param owner account holder
     * @return the new version (1)
     * @throws AccountException if the stream already has events
     */
    public long openAccount(String accountId, String owner) {
        if (store.version(accountId) != 0) {
            throw new AccountException("account " + accountId + " already exists");
        }
        return store.append(accountId, 0, List.of(new AccountOpened(owner)));
    }

    /**
     * Deposits money; see {@link BankAccount#deposit}.
     *
     * @param accountId account id
     * @param amountCents amount in cents
     * @return the new version
     */
    public long deposit(String accountId, long amountCents) {
        BankAccount account = load(accountId);
        return store.append(accountId, account.version(), account.deposit(amountCents));
    }

    /**
     * Withdraws money; see {@link BankAccount#withdraw}. The append carries the version the
     * balance was checked against, so a concurrent change makes it fail instead of overdrawing.
     *
     * @param accountId account id
     * @param amountCents amount in cents
     * @return the new version
     */
    public long withdraw(String accountId, long amountCents) {
        BankAccount account = load(accountId);
        return store.append(accountId, account.version(), account.withdraw(amountCents));
    }

    /**
     * Closes the account; see {@link BankAccount#close}.
     *
     * @param accountId account id
     * @return the new version
     */
    public long closeAccount(String accountId) {
        BankAccount account = load(accountId);
        return store.append(accountId, account.version(), account.close());
    }

    /**
     * Balance after replaying every event.
     *
     * @param accountId account id
     * @return balance in cents
     * @throws AccountException if the account does not exist
     */
    public long balance(String accountId) {
        BankAccount account = load(accountId);
        if (account.version() == 0) {
            throw new AccountException("unknown account " + accountId);
        }
        return account.balanceCents();
    }

    /**
     * Event type names of the stream, oldest first.
     *
     * @param accountId account id
     * @return type names; empty for an unknown account
     */
    public List<String> history(String accountId) {
        return store.readStream(accountId).stream().map(RecordedEvent::type).toList();
    }
}
