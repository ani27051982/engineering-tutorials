package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.participants.ShippingService;
import com.tutorials.saga.system.SagaSystem;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The choreographed saga: services react to each other's events and the order service
 * tracks progress and re-publishes when an event is lost.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ChoreographyTest {

    @Test
    void theSameThreeOutcomesWithoutAnOrchestrator() {
        SagaSystem s = World.system(World.quiet());
        SagaRecord ok = World.run(s, Mode.CHOREOGRAPHY, World.order("o-1"), 1_000);
        SagaRecord declined = World.run(s, Mode.CHOREOGRAPHY, World.order("o-2", "sku-1", 1, "tok_decline", null),
                1_000);
        SagaRecord empty = World.run(s, Mode.CHOREOGRAPHY, World.order("o-3", "sku-rare", 2, null, null), 1_000);
        assertEquals(SagaState.COMPLETED, ok.state);
        assertEquals(SagaState.COMPENSATED, declined.state);
        assertEquals("card declined", declined.reason);
        assertEquals(SagaState.COMPENSATED, empty.state);
        assertEquals(99, s.inventory().available("sku-1"));
        assertEquals(0, s.check().inconsistent());
    }

    @Test
    void aLostEventIsRepublishedByTheOrderServiceAndHandledOnce() {
        SagaSystem s = World.system(World.quiet());
        s.bus().script(m -> m.kind() == Kind.PAYMENT_CHARGED, MessageBus.Action.DROP, 0, 1);
        SagaRecord r = World.run(s, Mode.CHOREOGRAPHY, World.order("o-4"), 5_000);
        assertEquals(SagaState.COMPLETED, r.state);
        assertEquals(1, s.tracker().republished());
        assertEquals(1, s.shipping().bookingsFor(r.sagaId));
        assertEquals(1, s.payment().chargesFor(r.sagaId));
    }

    @Test
    void duplicatedEventsDoNotRepeatEffects() {
        SagaConfig c = World.quiet();
        c.duplicate = 1.0;
        SagaSystem s = World.system(c);
        SagaRecord r = World.run(s, Mode.CHOREOGRAPHY, World.order("o-1"), 2_000);
        assertEquals(SagaState.COMPLETED, r.state);
        assertEquals(1, s.payment().chargesFor(r.sagaId));
        assertEquals(1, s.shipping().bookingsFor(r.sagaId));
        assertEquals(0, s.check().inconsistent());
    }

    @Test
    void aStuckChoreographedSagaIsFlaggedOnceAndLogged() {
        List<String> logs = new ArrayList<>();
        SagaSystem s = new SagaSystem(World.quiet(), logs::add);
        s.inventory().stock("sku-1", 100);
        s.start();
        SagaRecord r = World.run(s, Mode.CHOREOGRAPHY,
                World.order("o-5", "sku-1", 1, null, ShippingService.POISON_ADDRESS), 60_000);
        assertTrue(r.stuck);
        assertEquals(1, s.tracker().stuckFlagged());
        assertEquals(1, logs.stream().filter(l -> l.contains("\"msg\":\"saga stuck\"")
                && l.contains("\"sagaId\":\"saga-o-5\"")).count());
    }
}
