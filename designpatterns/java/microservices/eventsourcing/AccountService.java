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

    /**
     * Runnable demo of the Event Sourcing lesson: an account's state is never stored, only its
     * events (opened, deposited, withdrawn, closed); the balance is rebuilt by replaying them.
     * Shows the history, a rejected overdraft that appends nothing, an append with a stale
     * expected version failing with a concurrency conflict, closing only an empty account, and the
     * closed account refusing work.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.eventsourcing.AccountService}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Event Sourcing: AccountService ==");
        EventStore<AccountEvent> store = new EventStore<>();
        AccountService accounts = new AccountService(store);
        System.out.println("openAccount(a1, ann) -> version " + accounts.openAccount("a1", "ann"));
        System.out.println("deposit(5000) -> version " + accounts.deposit("a1", 5_000));
        System.out.println("withdraw(1200) -> version " + accounts.withdraw("a1", 1_200));
        // The balance is derived: replay every event of the stream from the start.
        System.out.println("balance(a1) -> " + accounts.balance("a1") + ", load -> " + accounts.load("a1"));
        System.out.println("history(a1) -> " + accounts.history("a1"));
        try {
            accounts.withdraw("a1", 10_000);
        } catch (AccountException e) {
            System.out.println("withdraw(10000) -> error: " + e.getMessage() + "; stream version still " + store.version("a1"));
        }
        try {
            // A writer that loaded the account at version 1 is too late: optimistic concurrency.
            store.append("a1", 1, List.of(new MoneyDeposited(100)));
        } catch (ConcurrencyConflictException e) {
            System.out.println("append with stale expected version 1 -> error: " + e.getMessage());
        }
        try {
            accounts.closeAccount("a1");
        } catch (AccountException e) {
            System.out.println("closeAccount(a1) with money left -> error: " + e.getMessage());
        }
        System.out.println("withdraw(3800) -> version " + accounts.withdraw("a1", 3_800));
        System.out.println("closeAccount(a1) -> version " + accounts.closeAccount("a1") + ", open=" + accounts.load("a1").open());
        try {
            accounts.deposit("a1", 100);
        } catch (AccountException e) {
            System.out.println("deposit after close -> error: " + e.getMessage());
        }
        System.out.println("readAll(0) -> " + store.readAll(0).size() + " events in the global log");
    }
}
