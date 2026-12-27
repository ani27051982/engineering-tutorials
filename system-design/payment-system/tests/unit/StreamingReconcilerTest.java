package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.reconciliation.BreakReport;
import com.tutorials.payments.reconciliation.BreakReport.Kind;
import com.tutorials.payments.reconciliation.SettlementFeed;
import com.tutorials.payments.reconciliation.StreamLine;
import com.tutorials.payments.reconciliation.StreamingReconciler;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Reconciliation at scale: spill both streams into partitions, match each partition.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StreamingReconcilerTest {

    @Test
    void eachKindOfBreakIsFoundOnAHandMadeDay() throws InterruptedException {
        List<StreamLine> ours = List.of(
                new StreamLine(1, false, 0, 1_000, 100),
                new StreamLine(2, false, 0, 2_000, 200),   // provider never reports it
                new StreamLine(3, false, 1, 3_000, 300),   // provider says another amount
                new StreamLine(4, true, 0, 500, 400),      // refund, matched
                new StreamLine(5, false, 0, 700, 90_000)); // after the cutoff: pending
        List<StreamLine> theirs = List.of(
                new StreamLine(1, false, 0, 1_000, 110),
                new StreamLine(3, false, 1, 3_100, 310),
                new StreamLine(4, true, 0, 500, 410),
                new StreamLine(4, true, 0, 500, 410),      // reported twice
                new StreamLine(9, false, 2, 900, 500));    // we never booked it
        BreakReport r = StreamingReconciler.run(ours.iterator(), theirs.iterator(), 80_000, 4, 2);
        assertEquals(2, r.matched());
        assertEquals(1, r.pending());
        assertEquals(1, r.breaks().get(Kind.MISSING_FROM_PROVIDER));
        assertEquals(1, r.breaks().get(Kind.MISMATCHED));
        assertEquals(1, r.breaks().get(Kind.DUPLICATE_IN_REPORT));
        assertEquals(1, r.breaks().get(Kind.UNEXPECTED_IN_REPORT));
        assertTrue(r.text().contains("UNEXPECTED_IN_REPORT"));
    }

    @Test
    void anIdTheSortKeyCannotHoldIsRefusedNotMatchedWithAnother() {
        // Bug: the key kept 40 bits of the id, so 5 and 5 + 2^40 counted as the same charge.
        List<StreamLine> ours = List.of(new StreamLine(5, false, 0, 1_000, 100));
        for (long id : new long[] {5 + (1L << 40), 1L << 39, -1}) {
            List<StreamLine> theirs = List.of(new StreamLine(id, false, 0, 1_000, 0));
            assertThrows(IllegalArgumentException.class,
                    () -> StreamingReconciler.run(ours.iterator(), theirs.iterator(), 80_000, 1, 1));
        }
    }

    @Test
    void thePartitionCountAndThreadCountDoNotChangeTheResult() throws InterruptedException {
        SettlementFeed feed = SettlementFeed.standard(42, 50_000);
        BreakReport one = StreamingReconciler.run(feed.ledger(), feed.report(), feed.cutoff(), 1, 1);
        BreakReport many = StreamingReconciler.run(feed.ledger(), feed.report(), feed.cutoff(), 16, 4);
        assertEquals(one.matched(), many.matched());
        assertEquals(one.pending(), many.pending());
        assertEquals(one.breaks(), many.breaks());
        assertEquals(one.breakMinor(), many.breakMinor());
        assertEquals(one.samples(), many.samples());
        assertEquals(50_000, one.ourLines());
        assertTrue(many.largestPartition() < (many.ourLines() + many.reportLines()) / 16 * 12 / 10,
                "partitions are roughly even");
        assertEquals(one.ourLines(), one.matched() + one.pending() + one.breaks().get(Kind.MISSING_FROM_PROVIDER)
                + one.breaks().get(Kind.MISMATCHED));
    }
}
