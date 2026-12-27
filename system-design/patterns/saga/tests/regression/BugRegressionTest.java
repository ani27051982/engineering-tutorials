package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.examples.Scenarios;
import com.tutorials.saga.orchestration.OrchestratorInstance;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.participants.InventoryService.ReservationState;
import com.tutorials.saga.system.SagaSystem;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One test per bug this design prevents. Each test switches the countermeasure off to show
 * the bug happen, then on to show it gone, so a future change that quietly removes a
 * countermeasure fails here with the bug's name.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static SagaConfig quiet() {
        SagaConfig c = SagaConfig.defaults();
        c.instances = 1;
        c.partitions = 4;
        c.delaySigma = 0;
        c.serviceSigma = 0;
        return c;
    }

    private static SagaSystem system(SagaConfig c, Consumer<SagaSystem> faults) {
        SagaSystem s = new SagaSystem(c, null);
        s.inventory().stock("sku-1", 100);
        s.start();
        faults.accept(s);
        return s;
    }

    private static OrderDetails order(String id) {
        return new OrderDetails(id, "sku-1", 1, 1_000, null, null);
    }

    @Test
    void bugParticipantWithoutDedupeChargedTwiceOnADuplicatedCommand() {
        for (boolean dedupe : new boolean[] {false, true}) {
            SagaConfig c = quiet();
            c.dedupe = dedupe;
            SagaSystem s = system(c, x -> x.bus().script(m -> m.kind() == Kind.CHARGE_PAYMENT,
                    MessageBus.Action.DUPLICATE, 0, 1));
            s.startSaga(Mode.ORCHESTRATION, order("o-1"));
            s.scheduler().runFor(Scheduler.ms(2_000));
            assertEquals(dedupe ? 1 : 2, s.payment().chargesFor("saga-o-1"), "dedupe " + dedupe);
            assertEquals(dedupe ? 0 : 1, s.check().inconsistent(), "dedupe " + dedupe);
        }
    }

    @Test
    void bugRetryWithANewMessageIdBypassedDedupeAndShippedTwice() {
        for (boolean reuse : new boolean[] {false, true}) {
            SagaConfig c = quiet();
            c.reuseCommandId = reuse;
            SagaSystem s = system(c, x -> x.bus().script(m -> m.kind() == Kind.REPLY
                    && m.replyTo().startsWith("saga-o-1/ship"), MessageBus.Action.DROP, 0, 1));
            s.startSaga(Mode.ORCHESTRATION, order("o-1"));
            s.scheduler().runFor(Scheduler.ms(5_000));
            assertEquals(SagaState.COMPLETED, s.saga("saga-o-1").state);
            assertEquals(reuse ? 1 : 2, s.shipping().bookingsFor("saga-o-1"), "reuse " + reuse);
        }
    }

    @Test
    void bugZombieOrchestratorWithoutFencingReleasedStockOfARunningSaga() {
        Map<String, Object> unfenced = Scenarios.zombie(false);
        assertEquals(false, unfenced.get("consistent"));
        assertEquals("RELEASED", ((Map<?, ?>) unfenced.get("effects")).get("reservation"));
        Map<String, Object> fenced = Scenarios.zombie(true);
        assertEquals(true, fenced.get("consistent"));
        assertEquals("COMPLETED", fenced.get("finalState"));
        assertEquals(1L, fenced.get("fencedWrites"));
    }

    @Test
    void bugReleaseThatOvertookItsReserveLeakedStock() {
        for (boolean tombstones : new boolean[] {false, true}) {
            SagaConfig c = quiet();
            c.tombstones = tombstones;
            SagaSystem s = system(c, x -> x.bus().script(m -> m.kind() == Kind.RESERVE_INVENTORY,
                    MessageBus.Action.DELAY, Scheduler.ms(5_000), 10));
            s.startSaga(Mode.ORCHESTRATION, order("o-1"));
            s.scheduler().runFor(Scheduler.ms(20_000));
            assertEquals(SagaState.COMPENSATED, s.saga("saga-o-1").state);
            assertEquals(tombstones ? 0 : 1, s.inventory().pendingUnits(), "tombstones " + tombstones);
            assertEquals(tombstones ? ReservationState.TOMBSTONE : ReservationState.PENDING,
                    s.inventory().reservation("saga-o-1").state());
            assertEquals(tombstones ? 0 : 1, s.check().inconsistent());
        }
    }

    @Test
    void bugReadModifyWriteAcrossServicesOversoldTheLastItem() {
        Map<String, Object> lost = Scenarios.lostUpdate();
        assertEquals(1, ((Map<?, ?>) lost.get("blind read-modify-write")).get("oversold"));
        assertEquals(0, ((Map<?, ?>) lost.get("versioned write")).get("oversold"));
        assertEquals(0, ((Map<?, ?>) lost.get("conditional reserve")).get("oversold"));
    }

    @Test
    void bugCancelDuringPendingSagaChargedACancelledOrder() {
        Map<String, Object> dirty = Scenarios.dirtyRead();
        Map<?, ?> naive = (Map<?, ?>) dirty.get("c-3");
        assertEquals("CANCELLED", naive.get("orderStatus"));
        assertEquals(1, ((Map<?, ?>) naive.get("effects")).get("charges"));
        assertEquals(false, naive.get("consistent"));
        Map<?, ?> locked = (Map<?, ?>) dirty.get("c-2");
        assertEquals("TOO_LATE_PAYMENT_STARTED", locked.get("cancelResult"));
        assertEquals(true, locked.get("consistent"));
    }

    @Test
    void bugOrchestratorStateOnlyInMemoryLostSagasOnCrash() {
        for (boolean durable : new boolean[] {false, true}) {
            SagaConfig c = quiet();
            c.instances = 2;
            c.durableLog = durable;
            c.paymentService = Scheduler.ms(1_000);
            SagaSystem s = system(c, x -> { });
            for (int i = 0; i < 20; i++) {
                s.startSaga(Mode.ORCHESTRATION, order("o-" + i));
            }
            s.scheduler().runFor(Scheduler.ms(500));
            s.cluster().crash("orch-1");
            s.scheduler().runFor(Scheduler.ms(60_000));
            long pending = s.orders().all().stream()
                    .filter(o -> o.status() == OrderService.Status.PENDING).count();
            if (durable) {
                assertEquals(0, pending);
                assertEquals(0, s.inventory().pendingUnits());
            } else {
                assertTrue(pending > 0, "the crashed instance's sagas should be lost");
                assertTrue(s.inventory().pendingUnits() > 0, "their reserved stock stays locked");
            }
        }
    }

    @Test
    void bugRetriesWithoutJitterArrivedInLockstep() {
        Map<String, Object> without = Scenarios.retryStorm(false);
        Map<String, Object> with = Scenarios.retryStorm(true);
        assertEquals(200, without.get("completed"));
        assertEquals(200, with.get("completed"));
        int peakWithout = (int) without.get("busiest10msWindow");
        int peakWith = (int) with.get("busiest10msWindow");
        assertEquals(200, peakWithout, "every saga retries at the same instant");
        assertTrue(peakWith * 4 < peakWithout, "jitter spreads them: peak " + peakWith);
    }

    /**
     * The log used to learn a partition's new token only at the new owner's first write. A
     * zombie that woke up in the 0 to 50 ms before that write was still accepted: it released
     * the stock of a saga whose card the new owner then charged. This one only has the
     * "fixed" half: fencing was on when the bug happened.
     */
    @Test
    void bugZombieThatWokeBeforeTheNewOwnersFirstWriteSlippedPastTheFence() {
        SagaConfig c = quiet();
        c.instances = 2;
        c.maxReserveAttempts = 2;
        SagaSystem s = system(c, x -> { });
        s.scheduler().runUntil(Scheduler.ms(100));
        int i = 1;
        while (!s.cluster().liveOwner(Hashing.partition("z-" + i, c.partitions)).id().equals("orch-1")) {
            i++;
        }
        String sagaId = "saga-z-" + i;
        int p = Hashing.partition("z-" + i, c.partitions);
        s.bus().script(m -> m.kind() == Kind.REPLY && (sagaId + "/reserve").equals(m.replyTo()),
                MessageBus.Action.DROP, 0, 2);
        s.startSaga(Mode.ORCHESTRATION, order("z-" + i));
        OrchestratorInstance zombie = s.cluster().instance("orch-1");
        while (zombie.cached(sagaId) == null || zombie.cached(sagaId).attempts < 2) {
            s.scheduler().runNext();
        }
        zombie.pause();
        while (s.cluster().liveOwner(p) == null || !s.cluster().liveOwner(p).id().equals("orch-2")) {
            s.scheduler().runNext();
        }
        assertEquals("orch-1", s.saga(sagaId).writer, "orch-2 has the lease but has written nothing yet");
        zombie.resume();
        s.scheduler().runFor(Scheduler.ms(10_000));
        assertEquals(SagaState.COMPLETED, s.saga(sagaId).state, String.join("\n", s.saga(sagaId).history));
        assertEquals(1, s.payment().chargesFor(sagaId));
        assertEquals(ReservationState.COMMITTED, s.inventory().reservation(sagaId).state());
        assertEquals(1, s.log().fencedWrites());
        assertEquals(0, s.check().inconsistent());
    }
}
