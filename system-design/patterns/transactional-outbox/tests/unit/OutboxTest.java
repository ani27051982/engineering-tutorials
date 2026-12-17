package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.BackPressureException;
import com.tutorials.outbox.order.Order;
import com.tutorials.outbox.order.OrderResult;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.outbox.OutboxStats;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.VirtualClock;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The outbox table and the order service that writes to it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OutboxTest {

    private final VirtualClock clock = new VirtualClock(500);
    private final Database db = new Database(clock);
    private final Outbox outbox = new Outbox(db, 8, Outbox.Mode.POLLING);
    private final OrderService orders = new OrderService(db, outbox, BackPressure.off());

    @Test
    void anOrderAndItsEventCommitTogether() {
        OrderResult r = orders.create("o-1", "c-1", 1250);
        OutboxEvent ev = r.event();
        assertEquals("evt-1", ev.eventId());
        assertEquals(1, ev.aggregateSeq());
        assertEquals(outbox.partitionOf("o-1"), ev.partition());
        assertEquals(500, ev.createdAtMs());
        assertEquals(ev, db.get(Outbox.TABLE, Outbox.key(ev.partition(), 1)));
        assertEquals(1, outbox.pendingCount());
        assertEquals("NEW", orders.get("o-1").status(), "read-your-writes on the service's own database");
    }

    @Test
    void eventsOfOneOrderShareAPartitionAndCountUpTheSequence() {
        orders.create("o-1", "c-1", 1250);
        orders.changeStatus("o-1", "PAID");
        OrderResult shipped = orders.changeStatus("o-1", "SHIPPED");
        assertEquals(3, shipped.order().version());
        assertEquals(3, shipped.event().aggregateSeq());
        assertEquals("OrderShipped", shipped.event().type());
        int p = outbox.partitionOf("o-1");
        assertEquals(3, db.count(Outbox.TABLE, Outbox.from(p), Outbox.to(p)));
        assertThrows(IllegalStateException.class, () -> orders.changeStatus("o-1", "PAID"), "SHIPPED is final");
        assertThrows(NoSuchElementException.class, () -> orders.changeStatus("nope", "PAID"));
    }

    @Test
    void anIdenticalCreateIsAReplayAndADifferentOneIsRefused() {
        orders.create("o-1", "c-1", 1250);
        OrderResult again = orders.create("o-1", "c-1", 1250);
        assertTrue(again.replayed());
        assertEquals(1, outbox.pendingCount(), "no second event");
        assertThrows(IllegalStateException.class, () -> orders.create("o-1", "c-1", 999));
        assertThrows(IllegalArgumentException.class, () -> orders.create("o-2", "c-1", 0));
    }

    @Test
    void partitionsSpreadOrdersEvenly() {
        for (int i = 0; i < 8_000; i++) {
            Transaction tx = db.begin();
            outbox.append(tx, "o-" + i, 1, "OrderCreated", "{}");
            tx.commit();
        }
        OutboxStats s = outbox.stats(clock.millis());
        for (long n : s.pendingPerPartition()) {
            assertTrue(n > 850 && n < 1_150, "about 1,000 per partition: " + s.pendingPerPartition());
        }
    }

    @Test
    void cdcModeLeavesTheTableEmpty() {
        Database cdcDb = new Database(clock);
        Outbox cdc = new Outbox(cdcDb, 4, Outbox.Mode.CDC);
        new OrderService(cdcDb, cdc, BackPressure.off()).create("o-1", "c-1", 100);
        assertEquals(0, cdc.pendingCount());
        assertEquals(0, cdcDb.count(Outbox.TABLE, "", "\uffff"));
    }

    @Test
    void cleanupDeletesSentRowsAfterTheRetentionPeriod() {
        orders.create("o-1", "c-1", 100);
        int p = outbox.partitionOf("o-1");
        Transaction tx = db.begin();
        OutboxEvent ev = (OutboxEvent) tx.get(Outbox.TABLE, Outbox.key(p, 1));
        tx.put(Outbox.TABLE, Outbox.key(p, 1), ev.sent(clock.millis()));
        tx.commit();
        assertEquals(1, outbox.stats(clock.millis()).sentNotDeleted());
        assertEquals(0, outbox.cleanup(clock.millis() + 59_999, 60_000, 100), "still inside the retention period");
        assertEquals(1, outbox.cleanup(clock.millis() + 60_000, 60_000, 100));
        assertEquals(0, outbox.stats(clock.millis()).sentNotDeleted());
    }

    @Test
    void oldestPendingAgeIsTheAlertMetric() {
        orders.create("o-1", "c-1", 100);
        clock.advance(4_000);
        orders.create("o-2", "c-1", 100);
        assertEquals(4_000, outbox.stats(clock.millis()).oldestPendingAgeMs());
    }

    @Test
    void backPressureRefusesWritesWithHysteresis() {
        BackPressure bp = new BackPressure(3, 1);
        OrderService gated = new OrderService(db, outbox, bp);
        gated.create("o-1", "c", 1);
        gated.create("o-2", "c", 1);
        gated.create("o-3", "c", 1);
        assertThrows(BackPressureException.class, () -> gated.create("o-4", "c", 1));
        assertTrue(bp.engaged());
        assertTrue(bp.admit(1), "released at the low mark");
        assertTrue(!bp.admit(3), "and engaged again at the high mark");
        assertEquals(2, bp.refused());
    }

    @Test
    void anOrderMayMoveOnlyForward() {
        Order o = new Order("o", "c", 1, "NEW", 1);
        assertTrue(o.canMoveTo("PAID"));
        assertTrue(o.canMoveTo("CANCELLED"));
        assertTrue(!o.canMoveTo("SHIPPED"));
    }
}
