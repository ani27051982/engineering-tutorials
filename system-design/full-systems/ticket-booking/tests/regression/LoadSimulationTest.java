// Author: Animesh Kumar Dubey
package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.examples.Scenarios;
import com.tutorials.tickets.loadtest.FlashSaleSimulation.Result;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The shape of the flash-sale result, on top of the exact numbers in
 * {@code golden/load_test.json}: what must hold whatever the tuning.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private final List<Result> results = Scenarios.cachedResults();

    private Result row(String name) {
        return results.stream().filter(r -> r.config().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void noConfigurationSellsASeatTwiceOrChargesWithoutTickets() {
        assertEquals(5, results.size());
        for (Result r : results) {
            assertEquals(0, r.seatsSoldTwice(), r.config());
            assertEquals(0, r.paidWithoutTickets(), r.config());
            assertTrue(r.seatsSold() > 40_000, r.config() + " sold " + r.seatsSold());
        }
    }

    @Test
    void prioritySheddingKeepsCheckoutFastWhenBrowsingFloodsTheWebTier() {
        Result fifo = row("free-for-all");
        Result priority = row("+ priority shedding");
        assertTrue(fifo.checkoutP99Ms() > 100 * priority.checkoutP99Ms(),
                fifo.checkoutP99Ms() + " vs " + priority.checkoutP99Ms());
        assertTrue(fifo.checkoutShed() > 100_000);
        assertEquals(0, priority.checkoutShed());
        assertTrue(priority.browseShed() > fifo.browseShed());
    }

    @Test
    void perAccountLimitsTakeTheSeatsAwayFromBots() {
        Result before = row("+ priority shedding");
        Result after = row("+ per-account limits");
        assertTrue(before.botSeatPct() > 10, "bots " + before.botSeatPct());
        assertTrue(after.botSeatPct() < 2, "bots " + after.botSeatPct());
        assertTrue(after.humansWithSeats() > before.humansWithSeats());
    }

    @Test
    void theWaitingRoomKeepsFirstComeOrderAndCutsTheLoad() {
        Result open = row("+ per-account limits");
        Result room = row("+ waiting room");
        assertTrue(open.orderKeptPct() < 70, "order " + open.orderKeptPct());
        assertEquals(100.0, room.orderKeptPct());
        assertTrue(room.peakRequestsPerSec() * 10 < open.peakRequestsPerSec());
        assertEquals(0, room.browseShed() + room.checkoutShed());
        assertTrue(room.soldOutTold() > 900_000, "told " + room.soldOutTold());
    }

    @Test
    void pushedDeltasShowFewerPeopleASeatThatIsGone() {
        Result snapshots = row("+ waiting room");
        Result deltas = row("+ pushed seat deltas");
        assertTrue(deltas.staleUsers() * 2 < snapshots.staleUsers(), deltas.staleUsers() + " vs "
                + snapshots.staleUsers());
        assertTrue(deltas.sold90Sec() < snapshots.sold90Sec());
    }
}
