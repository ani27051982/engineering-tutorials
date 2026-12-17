package unit.microservices.eventsourcing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import microservices.eventsourcing.AccountClosed;
import microservices.eventsourcing.AccountEvent;
import microservices.eventsourcing.AccountException;
import microservices.eventsourcing.AccountOpened;
import microservices.eventsourcing.AccountService;
import microservices.eventsourcing.BankAccount;
import microservices.eventsourcing.ConcurrencyConflictException;
import microservices.eventsourcing.EventStore;
import microservices.eventsourcing.MoneyDeposited;
import microservices.eventsourcing.MoneyWithdrawn;
import microservices.eventsourcing.RecordedEvent;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for EventSourcing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EventSourcingTest {

    private final EventStore<AccountEvent> store = new EventStore<>();
    private final AccountService accounts = new AccountService(store);

    @Test
    void storeVersionsStreamsAndPositionsGlobally() {
        assertEquals(0, store.version("a"));
        assertEquals(2, store.append("a", 0, List.of(new AccountOpened("ann"), new MoneyDeposited(5))));
        assertEquals(1, store.append("b", 0, List.of(new AccountOpened("bob"))));
        assertEquals(List.of("a:1:1", "a:2:2", "b:1:3"), store.readAll(0).stream()
                .map(r -> r.streamId() + ":" + r.version() + ":" + r.position()).toList());
        assertEquals(List.of(new RecordedEvent<AccountEvent>("b", 1, 3, new AccountOpened("bob"))), store.readAll(2));
        assertTrue(store.readStream("missing").isEmpty());
    }

    @Test
    void wrongExpectedVersionConflicts() {
        store.append("a", 0, List.of(new AccountOpened("ann")));
        ConcurrencyConflictException e = assertThrows(ConcurrencyConflictException.class,
                () -> store.append("a", 0, List.of(new MoneyDeposited(1))));
        assertEquals("a", e.streamId());
        assertEquals(0, e.expected());
        assertEquals(1, e.actual());
        assertThrows(IllegalArgumentException.class, () -> store.append("a", 1, List.of()));
    }

    @Test
    void stateIsRebuiltByReplay() {
        assertEquals(1, accounts.openAccount("a1", "ann"));
        assertEquals(2, accounts.deposit("a1", 5000));
        assertEquals(3, accounts.withdraw("a1", 1200));
        assertEquals(new BankAccount("a1", "ann", 3800, true, 3), BankAccount.replay("a1", store.readStream("a1")));
        assertEquals(List.of("AccountOpened", "MoneyDeposited", "MoneyWithdrawn"), accounts.history("a1"));
    }

    @Test
    void noOverdraftButTheWholeBalanceIsFine() {
        accounts.openAccount("a1", "ann");
        accounts.deposit("a1", 100);
        assertThrows(AccountException.class, () -> accounts.withdraw("a1", 101));
        accounts.withdraw("a1", 100);
        assertEquals(0, accounts.balance("a1"));
    }

    @Test
    void amountsMustBePositive() {
        accounts.openAccount("a1", "ann");
        assertThrows(AccountException.class, () -> accounts.deposit("a1", 0));
        assertThrows(AccountException.class, () -> accounts.withdraw("a1", -1));
        assertEquals(1, store.version("a1"));
    }

    @Test
    void unknownAndClosedAccounts() {
        assertThrows(AccountException.class, () -> accounts.deposit("ghost", 1));
        assertThrows(AccountException.class, () -> accounts.balance("ghost"));
        assertTrue(accounts.history("ghost").isEmpty());
        accounts.openAccount("a1", "ann");
        assertEquals(2, accounts.closeAccount("a1"));
        assertThrows(AccountException.class, () -> accounts.deposit("a1", 1));
        assertThrows(AccountException.class, () -> accounts.withdraw("a1", 1));
        assertThrows(AccountException.class, () -> accounts.closeAccount("a1"));
        assertThrows(AccountException.class, () -> accounts.openAccount("a1", "bob"));
        assertEquals(0, accounts.balance("a1"));
    }

    @Test
    void closingNeedsAZeroBalance() {
        accounts.openAccount("a1", "ann");
        accounts.deposit("a1", 1);
        assertThrows(AccountException.class, () -> accounts.closeAccount("a1"));
    }

    @Test
    void decisionsReturnEventsAndChangeNothing() {
        BankAccount account = new BankAccount("a1", "ann", 50, true, 2);
        assertEquals(List.of(new MoneyWithdrawn(50)), account.withdraw(50));
        assertEquals(List.of(new MoneyDeposited(5)), account.deposit(5));
        assertEquals(List.of(new AccountClosed()), new BankAccount("a1", "ann", 0, true, 2).close());
        assertEquals(50, account.balanceCents());
    }
}
