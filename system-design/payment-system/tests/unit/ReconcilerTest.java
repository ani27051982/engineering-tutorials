package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.reconciliation.Discrepancy;
import com.tutorials.payments.reconciliation.ReconciliationReport;
import com.tutorials.payments.reconciliation.Reconciler;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 4: reconciliation of the ledger against the provider's settlement
 * report.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ReconcilerTest {

    private static final Instant T = Instant.parse("2026-05-01T09:00:00Z");
    private final ManualClock clock = new ManualClock(T);
    private final Ledger ledger = new Ledger(clock);

    @BeforeEach
    void open() {
        ledger.open("psp_receivable:USD", AccountType.ASSET, "USD");
        ledger.open("merchant_payable:USD", AccountType.LIABILITY, "USD");
    }

    private void capture(String payment, String charge, long amount) {
        ledger.post("CAPTURE", payment, charge, List.of(
                Entry.debit("psp_receivable:USD", amount), Entry.credit("merchant_payable:USD", amount)));
    }

    private ReconciliationReport run(List<SettlementLine> report, Instant cutoff) {
        return Reconciler.reconcile(ledger.journal(), c -> "psp_receivable:" + c, report, cutoff);
    }

    private static SettlementLine charge(String id, String ref, long gross) {
        return new SettlementLine(id, ref, SettlementLine.Type.CHARGE, gross, 0, "USD");
    }

    @Test
    void identicalSidesMatchCleanly() {
        capture("pay_1", "ch_1", 2000);
        ledger.post("REFUND", "pay_1", "re_1", List.of(
                Entry.debit("merchant_payable:USD", 500), Entry.credit("psp_receivable:USD", 500)));
        ReconciliationReport r = run(List.of(charge("ch_1", "pay_1", 2000),
                new SettlementLine("re_1", "pay_1", SettlementLine.Type.REFUND, 500, 0, "USD")), T);
        assertTrue(r.clean());
        assertEquals(List.of("ch_1", "re_1"), r.matched());
    }

    @Test
    void eachKindOfDiscrepancyLandsInItsBucket() {
        capture("pay_1", "ch_1", 2000); // provider reports 1999: mismatched
        capture("pay_2", "ch_2", 3000); // provider never reports it: missing
        ReconciliationReport r = run(List.of(charge("ch_1", "pay_1", 1999), charge("ch_9", "pay_9", 4200)), T);
        assertEquals(List.of(Discrepancy.Kind.MISMATCHED, Discrepancy.Kind.MISSING_FROM_PROVIDER,
                Discrepancy.Kind.UNEXPECTED_IN_REPORT), r.discrepancies().stream().map(Discrepancy::kind).toList());
        Discrepancy mismatch = r.discrepancies().get(0);
        assertEquals(2000, mismatch.ledgerMinor());
        assertEquals(1999, mismatch.providerMinor());
        assertEquals("amount", mismatch.note());
    }

    @Test
    void anIdTwiceOnOneSideIsADiscrepancyNotAMatch() {
        // Bug: both sides went into maps by id, so a capture booked twice, or a charge the
        // provider was about to pay out twice, vanished and the report was clean.
        capture("pay_1", "ch_1", 2000);
        capture("pay_1", "ch_1", 2000);
        capture("pay_2", "ch_2", 3000);
        ReconciliationReport r = run(List.of(charge("ch_1", "pay_1", 2000), charge("ch_2", "pay_2", 3000),
                charge("ch_2", "pay_2", 3000)), T);
        assertEquals(List.of("ch_1", "ch_2"), r.matched());
        assertFalse(r.clean());
        assertEquals(List.of("DUPLICATE_IN_LEDGER ch_1 2000 0", "DUPLICATE_IN_REPORT ch_2 0 3000"),
                r.discrepancies().stream().map(d -> d.kind() + " " + d.externalId() + " " + d.ledgerMinor() + " "
                        + d.providerMinor()).toList());
    }

    @Test
    void rowsPostedAfterTheCutoffArePendingNotMissing() {
        clock.advance(Duration.ofMinutes(10));
        capture("pay_1", "ch_1", 2000);
        ReconciliationReport r = run(List.of(), T.plus(Duration.ofMinutes(5)));
        assertEquals(List.of("ch_1"), r.pending());
        assertTrue(r.clean());
    }

    @Test
    void aCurrencyOrTypeDifferenceIsAMismatchEvenWhenAmountsAgree() {
        capture("pay_1", "ch_1", 2000);
        ReconciliationReport r = run(List.of(
                new SettlementLine("ch_1", "pay_1", SettlementLine.Type.REFUND, 2000, 0, "EUR")), T);
        assertEquals("currency USD vs EUR; type CHARGE vs REFUND", r.discrepancies().get(0).note());
    }
}
