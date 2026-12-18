// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.contention.ContentionBench;
import com.tutorials.tickets.contention.Strategy;
import com.tutorials.tickets.core.Scheduler;
import com.tutorials.tickets.loadtest.FlashSaleSimulation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The virtual clock and the two simulations on small workloads: same seed, same numbers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SimulationTest {

    @Test
    void theSchedulerRunsTasksInTimeOrderAndTiesInSubmissionOrder() {
        Scheduler s = new Scheduler();
        List<String> order = new ArrayList<>();
        s.at(30, () -> order.add("c"));
        s.at(10, () -> order.add("a"));
        s.at(10, () -> order.add("b"));
        Scheduler.Timer cancelled = s.at(20, () -> order.add("x"));
        cancelled.cancel();
        for (int i = 0; i < 2_000; i++) {
            long t = 1_000 + (i * 7919L) % 1_000;
            s.at(t, () -> order.add(""));
        }
        s.runUntil(30);
        assertEquals(List.of("a", "b", "c"), order);
        assertEquals(30, s.now());
        long last = -1;
        while (s.nextTime() != Long.MAX_VALUE) {
            long t = s.nextTime();
            assertTrue(t >= last);
            last = t;
            s.runNext();
        }
        assertEquals(2_003, s.executed());
    }

    private static FlashSaleSimulation.Workload small() {
        FlashSaleSimulation.Workload w = FlashSaleSimulation.Workload.standard();
        w.humans = 20_000;
        w.bots = 20;
        w.botIps = 2;
        w.sections = 10;
        w.rowsPerSection = 10;
        w.seatsPerRow = 20;
        w.workers = 4;
        w.shedLimit = 2_000;
        w.admitPerSec = 200;
        w.maxActive = 1_000;
        w.maxTimeMicros = 10 * 60 * 1_000_000L;
        return w;
    }

    @Test
    void aSmallFlashSaleIsDeterministicAndNeverSellsASeatTwice() {
        FlashSaleSimulation.Workload w = small();
        List<FlashSaleSimulation.Result> a = FlashSaleSimulation.runAll(w);
        List<FlashSaleSimulation.Result> b = FlashSaleSimulation.runAll(small());
        assertEquals(a, b);
        for (FlashSaleSimulation.Result r : a) {
            assertEquals(0, r.seatsSoldTwice(), r.config());
            assertEquals(0, r.paidWithoutTickets(), r.config());
            assertTrue(r.seatsSold() > 1_500, r.config() + " " + r.seatsSold());
        }
        assertEquals(100.0, a.get(3).orderKeptPct(), "the waiting room keeps arrival order");
    }

    @Test
    void tooManyPeopleForTheIdPackingAreRefused() {
        FlashSaleSimulation.Workload w = small();
        w.humans = 3_000_000;
        assertThrows(IllegalArgumentException.class,
                () -> FlashSaleSimulation.run(w, FlashSaleSimulation.configs().get(0)));
    }

    @Test
    void theContentionBenchIsDeterministicAndTheHoldServiceIsFastest() {
        ContentionBench.Workload w = ContentionBench.Workload.standard();
        w.ratePerSec = 2_000;
        w.durationMicros = 500_000;
        ContentionBench.Result mem = ContentionBench.run(w, Strategy.IN_MEMORY);
        assertEquals(mem, ContentionBench.run(w, Strategy.IN_MEMORY));
        ContentionBench.Result opt = ContentionBench.run(w, Strategy.OPTIMISTIC);
        assertTrue(mem.p99Ms() < opt.p99Ms());
        assertEquals(mem.buyers(), opt.buyers(), "the same buyers in every strategy");
        assertEquals(0, mem.timeouts() + mem.deadlocks());
    }
}
