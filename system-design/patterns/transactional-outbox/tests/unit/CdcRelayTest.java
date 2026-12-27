package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.outbox.OutboxStats;
import com.tutorials.outbox.relay.CdcRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.SlotBacklog;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The log-tailing relay: commit order, stored position, crash and restart, broker failures,
 * dead letters.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CdcRelayTest {

    private final VirtualClock clock = new VirtualClock(1_000);
    private final Database db = new Database(clock);
    private final Outbox outbox = new Outbox(db, 4, Outbox.Mode.CDC);
    private final OrderService orders = new OrderService(db, outbox, BackPressure.off());
    private final MessageBroker broker = new MessageBroker(clock, 1);
    private final CdcRelay cdc = new CdcRelay("cdc", outbox, broker, "slot", 1_000, PublishObserver.NONE);

    private List<String> published() {
        List<String> out = new ArrayList<>();
        for (Message m : broker.fetch(0, 0, Integer.MAX_VALUE)) {
            out.add(m.eventId());
        }
        return out;
    }

    @Test
    void eventsComeOutInCommitOrderNotIdOrder() {
        Transaction slow = db.begin();
        outbox.append(slow, "o-1", 1, "OrderCreated", "{}");
        Transaction fast = db.begin();
        outbox.append(fast, "o-2", 1, "OrderCreated", "{}");
        fast.commit();
        slow.commit();
        assertEquals(2, cdc.step());
        assertEquals(List.of("evt-2", "evt-1"), published());
        assertEquals(db.wal().lastLsn(), cdc.position());
    }

    @Test
    void aCrashBeforeStoringThePositionRepublishesFromTheSlot() {
        orders.create("o-1", "c", 1);
        cdc.step();
        orders.create("o-2", "c", 1);
        cdc.crashAfterNextPublish();
        assertThrows(SimulatedCrashException.class, cdc::step);
        long stored = db.slotPosition("slot");
        cdc.restart();
        assertEquals(stored, cdc.position());
        assertEquals(1, cdc.step(), "evt-2 again");
        assertEquals(List.of("evt-1", "evt-2", "evt-2"), published());
    }

    @Test
    void aRetryableFailureStoresOnlyFullyPublishedTransactions() {
        orders.create("o-1", "c", 1);
        orders.create("o-2", "c", 1);
        broker.loseAckEvery(2);
        CdcRelay.Batch batch = cdc.read();
        CdcRelay.Published p = cdc.publish(batch);
        assertEquals(1, p.published());
        assertTrue(p.failure() != null);
        cdc.storePosition(p);
        assertTrue(cdc.position() < batch.endLsn(), "stopped after the first transaction");
        broker.loseAckEvery(0);
        assertEquals(1, cdc.step());
        assertEquals(List.of("evt-1", "evt-2", "evt-2"), published(), "evt-2 was stored before its ack was lost");
    }

    @Test
    void aRefusedEventIsDeadLetteredAndAMarkerPublishedInItsPlace() {
        broker.setMaxPayloadBytes(120);
        orders.create("o-1", "c-" + "x".repeat(200), 1);
        orders.create("o-2", "c", 1);
        cdc.step();
        assertEquals(1, outbox.deadLetteredCount());
        List<Message> all = broker.fetch(0, 0, 10);
        assertEquals(OutboxEvent.DEAD_LETTERED, all.get(0).type());
        assertEquals("o-1", all.get(0).aggregateId());
        assertEquals("OrderCreated", all.get(1).type());
    }

    @Test
    void readingIgnoresOtherTablesButMovesThePositionPastThem() {
        Transaction tx = db.begin();
        tx.put("unrelated", "k", "v");
        tx.commit();
        CdcRelay.Batch b = cdc.read();
        assertTrue(b.events().isEmpty());
        assertEquals(db.wal().lastLsn(), b.endLsn());
    }

    @Test
    void aTransactionLongerThanOneReadIsStillPublished() {
        CdcRelay small = new CdcRelay("small", outbox, broker, "small-slot", 3, PublishObserver.NONE);
        Transaction tx = db.begin();
        for (int i = 0; i < 20; i++) {
            tx.put("import", "row-" + i, i);
        }
        outbox.append(tx, "o-1", 1, "OrderCreated", "{}");
        tx.commit();
        orders.create("o-2", "c", 1);
        for (int i = 0; i < 5; i++) {
            small.step();
        }
        assertEquals(List.of("evt-1", "evt-2"), published(), "a read of 3 records never reached the COMMIT");
        assertEquals(db.wal().lastLsn(), small.position());
        assertThrows(IllegalArgumentException.class,
                () -> new CdcRelay("none", outbox, broker, "no-slot", 0, PublishObserver.NONE));
    }

    @Test
    void aFailedPublishBacksOffAndARestartForgetsThePause() {
        orders.create("o-1", "c", 1);
        broker.setDown(true);
        assertEquals(0, cdc.step());
        broker.setDown(false);
        assertEquals(0, cdc.step(), "still backing off, no publish call");
        assertEquals(1, broker.publishCalls());
        clock.advance(50); // the first ceiling is 50 ms
        assertEquals(1, cdc.step());

        orders.create("o-2", "c", 1);
        broker.setDown(true);
        assertEquals(0, cdc.step());
        broker.setDown(false);
        cdc.restart();
        assertEquals(1, cdc.step(), "the back-off lives in memory: a restarted relay tries at once");
    }

    @Test
    void theSlotBacklogCountsWhatTheEmptyTableHides() {
        SlotBacklog backlog = new SlotBacklog(db, "slot", outbox.partitions());
        orders.create("o-1", "c", 1);
        clock.advance(4_000);
        orders.create("o-2", "c", 1);
        assertEquals(0, outbox.pendingCount(), "the table is empty in CDC mode");
        assertEquals(2, backlog.pendingCount());
        OutboxStats s = backlog.stats(outbox.stats(clock.millis()), clock.millis());
        assertEquals(4_000, s.oldestPendingAgeMs());
        assertEquals(2, s.pendingPerPartition().stream().mapToLong(Long::longValue).sum());
        cdc.crashAfterNextPublish();
        assertThrows(SimulatedCrashException.class, cdc::step);
        assertEquals(2, backlog.pendingCount(), "published, but the position was not stored: still pending");
        cdc.restart();
        cdc.step();
        db.checkpoint(); // truncates the log up to the slot
        assertEquals(0, backlog.pendingCount());
        orders.create("o-3", "c", 1);
        cdc.step();
        db.checkpoint();
        orders.create("o-4", "c", 1);
        assertEquals(1, backlog.pendingCount(), "reads on from the slot when its own place was truncated");
    }
}
