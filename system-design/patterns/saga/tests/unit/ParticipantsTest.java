package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.bus.Outcome;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.participants.InventoryService;
import com.tutorials.saga.participants.InventoryService.ReservationState;
import com.tutorials.saga.participants.Participant;
import com.tutorials.saga.participants.PaymentService;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Participants on their own: the inventory's pending states and tombstones, the
 * conditional reserve, the versioned write, and the inbox that makes every participant
 * idempotent by message id.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ParticipantsTest {

    private final Scheduler s = new Scheduler();
    private final SagaConfig c = World.quiet();
    private final MessageBus bus = new MessageBus(s, c, new SplittableRandom(1));
    private final List<Message> replies = new ArrayList<>();

    ParticipantsTest() {
        bus.subscribe(Participant.ORCHESTRATOR, replies::add);
    }

    private InventoryService inventory() {
        InventoryService inv = new InventoryService(s, bus, c, new SplittableRandom(2));
        inv.stock("sku-1", 10);
        return inv;
    }

    private static OrderDetails order(String id) {
        return new OrderDetails(id, "sku-1", 3, 500, null, null);
    }

    @Test
    void reserveIsPendingUntilCommittedAndReleaseGivesTheUnitsBack() {
        InventoryService inv = inventory();
        assertEquals(Outcome.OK, inv.reserve("s1", "sku-1", 3).outcome());
        assertEquals(ReservationState.PENDING, inv.reservation("s1").state());
        assertEquals(7, inv.available("sku-1"));
        assertEquals(3, inv.pendingUnits());
        assertEquals(Outcome.OK, inv.commit("s1").outcome());
        assertEquals(ReservationState.COMMITTED, inv.reservation("s1").state());
        assertEquals(Outcome.REJECTED, inv.release("s1", "sku-1", 3).outcome());
        assertEquals(Outcome.OK, inv.reserve("s2", "sku-1", 2).outcome());
        assertEquals(Outcome.OK, inv.release("s2", "sku-1", 2).outcome());
        assertEquals(7, inv.available("sku-1"));
        assertEquals(0, inv.imbalance());
    }

    @Test
    void conditionalReserveRefusesWhatIsNotThere() {
        InventoryService inv = inventory();
        assertEquals(Outcome.OK, inv.reserve("a", "sku-1", 10).outcome());
        assertEquals("out of stock", inv.reserve("b", "sku-1", 1).reason());
        assertEquals(0, inv.available("sku-1"));
    }

    @Test
    void aReleaseThatArrivesFirstLeavesATombstoneThatRefusesTheLateReserve() {
        InventoryService inv = inventory();
        assertEquals("nothing reserved: tombstone written", inv.release("s1", "sku-1", 3).reason());
        assertEquals("reservation already cancelled", inv.reserve("s1", "sku-1", 3).reason());
        assertEquals(10, inv.available("sku-1"));
        assertEquals(1, inv.lateReservesRefused());
    }

    @Test
    void versionedWriteRefusesAStaleRead() {
        InventoryService inv = inventory();
        var a = inv.read("sku-1");
        var b = inv.read("sku-1");
        assertEquals(true, inv.write("sku-1", a.available() - 1, a.version()));
        assertEquals(false, inv.write("sku-1", b.available() - 1, b.version()));
        assertEquals(9, inv.available("sku-1"));
    }

    @Test
    void aDuplicateCommandIsAnsweredFromTheInboxWithoutRunningAgain() {
        PaymentService pay = new PaymentService(s, bus, c, new SplittableRandom(3));
        Message cmd = Message.command("s1/charge", Kind.CHARGE_PAYMENT, "s1", 0, order("o1"));
        bus.publish("payment", cmd);
        bus.publish("payment", cmd);
        s.runFor(Scheduler.ms(200));
        assertEquals(1, pay.chargesFor("s1"));
        assertEquals(1, pay.executed());
        assertEquals(1, pay.duplicatesSkipped());
        assertEquals(2, replies.size());
        assertEquals(replies.get(0).reason(), replies.get(1).reason());
    }

    @Test
    void withoutTheInboxADuplicateCommandChargesTwice() {
        c.dedupe = false;
        PaymentService pay = new PaymentService(s, bus, c, new SplittableRandom(3));
        Message cmd = Message.command("s1/charge", Kind.CHARGE_PAYMENT, "s1", 0, order("o1"));
        bus.publish("payment", cmd);
        bus.publish("payment", cmd);
        s.runFor(Scheduler.ms(200));
        assertEquals(2, pay.chargesFor("s1"));
    }

    @Test
    void unavailableAnswersAreNotRememberedSoTheRetrySucceeds() {
        PaymentService pay = new PaymentService(s, bus, c, new SplittableRandom(3));
        pay.scriptUnavailable(m -> true, 1);
        Message cmd = Message.command("s1/charge", Kind.CHARGE_PAYMENT, "s1", 0, order("o1"));
        bus.publish("payment", cmd);
        s.runFor(Scheduler.ms(200));
        bus.publish("payment", cmd);
        s.runFor(Scheduler.ms(200));
        assertEquals(List.of(Outcome.UNAVAILABLE, Outcome.OK), replies.stream().map(Message::outcome).toList());
        assertEquals(1, pay.chargesFor("s1"));
        assertEquals(1, pay.transientFailures());
    }

    @Test
    void aDeclinedCardIsDeclinedOnEveryRetry() {
        PaymentService pay = new PaymentService(s, bus, c, new SplittableRandom(3));
        OrderDetails o = new OrderDetails("o1", "sku-1", 1, 100, "tok_decline", null);
        assertEquals(Outcome.REJECTED, pay.charge("s1", o).outcome());
        assertEquals(Outcome.REJECTED, pay.charge("s1", o).outcome());
        assertEquals(0, pay.charges());
        assertEquals(2, pay.declines());
    }
}
