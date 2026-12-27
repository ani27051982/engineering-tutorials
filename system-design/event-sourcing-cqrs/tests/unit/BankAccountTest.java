package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.snapshot.Snapshot;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 1 (aggregate and events) and example 3 (replay) in isolation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BankAccountTest {

    private static BankAccount openWith(long balance) {
        BankAccount account = BankAccount.empty("a1");
        account.open("Ada").forEach(account::apply);
        if (balance > 0) {
            account.deposit(balance).forEach(account::apply);
        }
        return account;
    }

    @Test
    void decideMethodsReturnEventsWithoutChangingState() {
        BankAccount account = BankAccount.empty("a1");
        List<AccountEvent> events = account.open("Ada");
        assertEquals(List.of(new AccountOpened("a1", "Ada")), events);
        assertFalse(account.isOpen());
        assertEquals(0, account.version());
    }

    @Test
    void applyEvolvesStateAndVersion() {
        BankAccount account = openWith(1_000);
        account.withdraw(300).forEach(account::apply);
        assertEquals(700, account.balanceCents());
        assertEquals(3, account.version());
        assertEquals("Ada", account.owner());
    }

    @Test
    void replayRebuildsTheSameStateAsLiveUpdates() {
        List<AccountEvent> history = List.of(
                new AccountOpened("a1", "Ada"),
                new MoneyDeposited("a1", 5_000),
                new MoneyWithdrawn("a1", 1_250),
                new MoneyDeposited("a1", 250));
        BankAccount replayed = BankAccount.replay("a1", history);
        assertEquals(4_000, replayed.balanceCents());
        assertEquals(4, replayed.version());
        assertTrue(replayed.isOpen());
    }

    @Test
    void cannotOpenTwiceOrWithBlankOwner() {
        BankAccount account = openWith(0);
        assertEquals(DomainException.Reason.ALREADY_EXISTS,
                assertThrows(DomainException.class, () -> account.open("Bob")).reason());
        assertEquals(DomainException.Reason.INVALID_ARGUMENT,
                assertThrows(DomainException.class, () -> BankAccount.empty("x").open(" ")).reason());
    }

    @Test
    void depositAndWithdrawRequireAnOpenAccountAndPositiveAmounts() {
        BankAccount closed = BankAccount.empty("nope");
        assertEquals(DomainException.Reason.NOT_FOUND,
                assertThrows(DomainException.class, () -> closed.deposit(1)).reason());
        BankAccount account = openWith(100);
        assertEquals(DomainException.Reason.INVALID_ARGUMENT,
                assertThrows(DomainException.class, () -> account.deposit(0)).reason());
        assertEquals(DomainException.Reason.INVALID_ARGUMENT,
                assertThrows(DomainException.class, () -> account.withdraw(-5)).reason());
    }

    @Test
    void cannotOverdraw() {
        BankAccount account = openWith(100);
        DomainException e = assertThrows(DomainException.class, () -> account.withdraw(101));
        assertEquals(DomainException.Reason.INSUFFICIENT_FUNDS, e.reason());
        assertEquals(100, account.balanceCents());
    }

    @Test
    void snapshotRoundTrip() {
        BankAccount account = openWith(4_200);
        Snapshot snapshot = account.toSnapshot();
        assertEquals(new Snapshot("a1", 2, "Ada", 4_200), snapshot);
        BankAccount restored = BankAccount.fromSnapshot(snapshot);
        assertEquals(account.balanceCents(), restored.balanceCents());
        assertEquals(account.version(), restored.version());
        assertTrue(restored.isOpen());
    }

    @Test
    void eventsValidateThemselvesAndHaveStableTypeNames() {
        assertThrows(IllegalArgumentException.class, () -> new MoneyDeposited("a1", 0));
        assertThrows(IllegalArgumentException.class, () -> new MoneyWithdrawn("a1", -1));
        assertEquals("MoneyWithdrawn", new MoneyWithdrawn("a1", 1).type());
        assertThrows(IllegalArgumentException.class, () -> BankAccount.empty("a1").apply(new AccountOpened("b2", "x")));
    }

    @Test
    void anAmountThatWouldOverflowTheBalanceIsRefused() {
        BankAccount account = openWith(Long.MAX_VALUE - 10);
        for (Runnable tooMuch : List.<Runnable>of(() -> account.deposit(11),
                () -> account.creditForTransfer("t1", "b", 11))) {
            assertEquals(DomainException.Reason.INVALID_ARGUMENT,
                    assertThrows(DomainException.class, tooMuch::run).reason());
        }
        account.deposit(10).forEach(account::apply);
        assertEquals(Long.MAX_VALUE, account.balanceCents());
    }

    @Test
    void aStreamHoldsEitherTheCreditOrItsCancellation() {
        BankAccount credited = openWith(0);
        credited.creditForTransfer("t1", "b", 5).forEach(credited::apply);
        assertTrue(credited.cancelCredit("t1", "gave up").isEmpty(), "too late to cancel: the money is here");

        BankAccount cancelled = openWith(0);
        cancelled.cancelCredit("t1", "gave up").forEach(cancelled::apply);
        assertTrue(cancelled.cancelCredit("t1", "gave up").isEmpty(), "a repeat is a no-op");
        assertThrows(DomainException.class, () -> cancelled.creditForTransfer("t1", "b", 5));
        assertEquals(1, cancelled.creditForTransfer("t2", "b", 5).size(), "other transfers are not affected");
    }

    @Test
    void anAccountCanBeOpenedAfterATransferToItWasCancelled() {
        BankAccount unknown = BankAccount.empty("a1");
        unknown.cancelCredit("t1", "NOT_FOUND").forEach(unknown::apply);
        BankAccount loaded = BankAccount.fromSnapshot(unknown.toSnapshot());
        assertFalse(loaded.isOpen(), "a cancelled transfer does not open an account");
        loaded.open("Ada").forEach(loaded::apply);
        assertTrue(loaded.isOpen());
        assertThrows(DomainException.class, () -> loaded.creditForTransfer("t1", "b", 5), "the old credit stays out");
    }
}
