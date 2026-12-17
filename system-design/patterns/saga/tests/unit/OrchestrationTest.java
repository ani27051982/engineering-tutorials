package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.participants.ShippingService;
import com.tutorials.saga.system.SagaSystem;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The orchestrated saga: the three outcomes, compensation before the pivot, retries after
 * it, cancellation against the semantic lock, timeouts and the stuck-saga sweeper.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OrchestrationTest {

    @Test
    void aHappyOrderReservesChargesShipsAndCommits() {
        SagaSystem s = World.system(World.quiet());
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-1"), 1_000);
        assertEquals(SagaState.COMPLETED, r.state);
        assertEquals(OrderService.Status.APPROVED, s.orders().get("o-1").status());
        assertEquals(1, s.payment().chargesFor(r.sagaId));
        assertEquals(1, s.shipping().bookingsFor(r.sagaId));
        assertEquals(99, s.inventory().available("sku-1"));
        assertEquals(0, s.inventory().pendingUnits());
        assertEquals(8, s.bus().deliveriesFor(r.sagaId));
        assertEquals(52_400, r.durationMicros());
    }

    @Test
    void aDeclinedCardReleasesTheReservation() {
        SagaSystem s = World.system(World.quiet());
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-2", "sku-1", 1, "tok_decline", null), 1_000);
        assertEquals(SagaState.COMPENSATED, r.state);
        assertEquals("card declined", r.reason);
        assertEquals(100, s.inventory().available("sku-1"));
        assertEquals(OrderService.Status.REJECTED, s.orders().get("o-2").status());
    }

    @Test
    void outOfStockEndsTheSagaWithNothingToUndo() {
        SagaSystem s = World.system(World.quiet());
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-3", "sku-rare", 2, null, null), 1_000);
        assertEquals(SagaState.COMPENSATED, r.state);
        assertEquals("out of stock", r.reason);
        assertEquals(0, s.payment().charges());
    }

    @Test
    void startingTheSameOrderTwiceStartsOneSaga() {
        SagaSystem s = World.system(World.quiet());
        s.startSaga(Mode.ORCHESTRATION, World.order("o-1"));
        s.startSaga(Mode.ORCHESTRATION, World.order("o-1"));
        s.scheduler().runFor(Scheduler.ms(1_000));
        assertEquals(1, s.allSagas().size());
        assertEquals(1, s.payment().chargesFor("saga-o-1"));
    }

    @Test
    void aLostReplyIsRetriedWithTheSameCommandIdAndAnsweredFromTheInbox() {
        SagaSystem s = World.system(World.quiet());
        s.bus().script(m -> m.kind() == Kind.REPLY && "saga-o-1/charge".equals(m.replyTo()),
                MessageBus.Action.DROP, 0, 1);
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-1"), 5_000);
        assertEquals(SagaState.COMPLETED, r.state);
        assertEquals(1, s.payment().chargesFor(r.sagaId));
        assertEquals(1, s.payment().duplicatesSkipped());
        assertTrue(r.history.stream().anyMatch(h -> h.contains("timeout after 1000 ms")), String.join("\n", r.history));
    }

    @Test
    void stepsAfterThePivotAreRetriedUntilTheyWorkNeverCompensated() {
        SagaSystem s = World.system(World.quiet());
        s.shipping().scriptUnavailable(m -> true, 6);
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-1"), 30_000);
        assertEquals(SagaState.COMPLETED, r.state);
        assertEquals(1, s.payment().chargesFor(r.sagaId));
        assertEquals(6, s.shipping().transientFailures());
    }

    @Test
    void aReserveThatNeverAnswersIsGivenUpAndCompensatedBeforeThePivot() {
        SagaSystem s = World.system(World.quiet());
        s.bus().script(m -> m.kind() == Kind.RESERVE_INVENTORY, MessageBus.Action.DROP, 0, 100);
        SagaRecord r = World.run(s, Mode.ORCHESTRATION, World.order("o-1"), 30_000);
        assertEquals(SagaState.COMPENSATED, r.state);
        assertEquals("no answer from inventory after 5 attempts", r.reason);
        assertEquals(0, s.payment().charges());
    }

    @Test
    void cancelBeforeThePivotCompensatesAndCancelAfterItIsRefused() {
        SagaConfig c = World.quiet();
        c.paymentService = Scheduler.ms(500);
        SagaSystem s = World.system(c);
        s.startSaga(Mode.ORCHESTRATION, World.order("early"));
        assertEquals(SagaSystem.CancelResult.WILL_CANCEL_BEFORE_PAYMENT, s.cancel("early"));
        s.startSaga(Mode.ORCHESTRATION, World.order("late"));
        s.scheduler().runFor(Scheduler.ms(100));
        assertEquals(SagaSystem.CancelResult.TOO_LATE_PAYMENT_STARTED, s.cancel("late"));
        s.scheduler().runFor(Scheduler.ms(3_000));
        assertEquals(SagaState.COMPENSATED, s.saga("saga-early").state);
        assertEquals(0, s.payment().chargesFor("saga-early"));
        assertEquals(SagaState.COMPLETED, s.saga("saga-late").state);
        assertEquals(SagaSystem.CancelResult.ALREADY_ENDED, s.cancel("late"));
        assertEquals(0, s.check().inconsistent());
    }

    @Test
    void theSweeperFlagsASagaThatMakesNoProgress() {
        SagaSystem s = World.system(World.quiet());
        SagaRecord r = World.run(s, Mode.ORCHESTRATION,
                World.order("o-5", "sku-1", 1, null, ShippingService.POISON_ADDRESS), 40_000);
        assertEquals(SagaState.SHIPPING, r.state);
        assertTrue(r.stuck);
        assertEquals(1, s.check().stuck());
        assertNull(s.problem(r), "stuck is not inconsistent: it is still retrying");
    }

    @Test
    void sagasResumeFromTheLogWhenTheirOrchestratorCrashes() {
        SagaConfig c = World.quiet();
        c.instances = 2;
        c.paymentService = Scheduler.ms(1_000);
        SagaSystem s = World.system(c);
        for (int i = 0; i < 20; i++) {
            s.startSaga(Mode.ORCHESTRATION, World.order("o-" + i));
        }
        s.scheduler().runFor(Scheduler.ms(500));
        s.cluster().crash("orch-1");
        s.scheduler().runFor(Scheduler.ms(10_000));
        for (SagaRecord r : s.allSagas()) {
            assertEquals(SagaState.COMPLETED, r.state, r.sagaId);
            assertEquals(1, s.payment().chargesFor(r.sagaId), r.sagaId);
        }
        assertTrue(s.cluster().instance("orch-2").resumed() > 0);
        assertFalse(s.cluster().ownership().containsValue("-"));
        assertEquals(0, s.check().inconsistent());
    }
}
