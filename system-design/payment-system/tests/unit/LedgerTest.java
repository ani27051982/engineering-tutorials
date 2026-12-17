package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.ledger.UnbalancedTransactionException;
import com.tutorials.payments.support.ManualClock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 2: the double-entry ledger.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LedgerTest {

    private final Ledger ledger = new Ledger(new ManualClock(Instant.parse("2026-05-01T09:00:00Z")));

    @BeforeEach
    void openAccounts() {
        ledger.open("receivable", AccountType.ASSET, "USD");
        ledger.open("payable", AccountType.LIABILITY, "USD");
        ledger.open("fees", AccountType.REVENUE, "USD");
        ledger.open("eur_cash", AccountType.ASSET, "EUR");
    }

    @Test
    void aBalancedCaptureMovesEveryBalanceOnItsNormalSide() {
        LedgerTransaction tx = ledger.post("CAPTURE", "pay_1", "ch_1", List.of(
                Entry.debit("receivable", 2000), Entry.credit("payable", 1912), Entry.credit("fees", 88)));
        assertEquals("tx-1", tx.id());
        assertEquals(2000, ledger.balance("receivable"));
        assertEquals(1912, ledger.balance("payable"));
        assertEquals(88, ledger.balance("fees"));
        assertArrayEquals(new long[] {2000, 2000}, ledger.trialBalance());
    }

    @Test
    void anUnbalancedTransactionIsRejectedAndNothingIsPosted() {
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("CAPTURE", "pay_1", null, List.of(
                Entry.debit("receivable", 2000), Entry.credit("payable", 1999))));
        assertEquals(0, ledger.journal().size());
        assertEquals(0, ledger.balance("receivable"));
    }

    @Test
    void everyRuleIsCheckedBeforePosting() {
        assertThrows(UnbalancedTransactionException.class,
                () -> ledger.post("X", "r", null, List.of(Entry.debit("receivable", 1))));
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("X", "r", null,
                List.of(Entry.debit("receivable", 0), Entry.credit("payable", 0))));
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("X", "r", null,
                List.of(Entry.debit("receivable", 5), Entry.credit("nope", 5))));
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("X", "r", null,
                List.of(Entry.debit("eur_cash", 5), Entry.credit("payable", 5))));
        assertEquals(0, ledger.journal().size());
    }

    @Test
    void sumsThatWouldOverflowAreRejectedNotWrapped() {
        // Two debits of MAX/2+1 wrap to a negative total; an unchecked sum could then "balance".
        long half = Long.MAX_VALUE / 2 + 1;
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("X", "r", null, List.of(
                Entry.debit("receivable", half), Entry.debit("receivable", half),
                Entry.credit("payable", Long.MAX_VALUE))));
    }

    @Test
    void aReversalMirrorsTheOriginalAndCanOnlyHappenOnce() {
        LedgerTransaction tx = ledger.post("CAPTURE", "pay_1", "ch_1", List.of(
                Entry.debit("receivable", 500), Entry.credit("payable", 500)));
        LedgerTransaction rev = ledger.reverse(tx.id());
        assertEquals("REVERSAL", rev.kind());
        assertEquals(tx.id(), rev.externalId());
        assertEquals(0, ledger.balance("receivable"));
        assertEquals(0, ledger.balance("payable"));
        assertEquals(2, ledger.transactionsFor("pay_1").size());
        assertThrows(IllegalStateException.class, () -> ledger.reverse(tx.id()));
    }

    @Test
    void reopeningAnAccountIsHarmlessButChangingItsTypeIsNot() {
        assertEquals(AccountType.ASSET, ledger.open("receivable", AccountType.ASSET, "USD").type());
        assertThrows(IllegalArgumentException.class, () -> ledger.open("receivable", AccountType.LIABILITY, "USD"));
    }
}
