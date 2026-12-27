package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.consumer.NaiveConsumer;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.DualWriteOrderService;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.relay.CdcRelay;
import com.tutorials.outbox.relay.PartitionLeases;
import com.tutorials.outbox.relay.PollingRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.RelayConfig;
import com.tutorials.outbox.store.CrashPoint;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named bugs: each test shows the failure of a naive design (or a bug found while building
 * this lesson) and checks that the code here does not have it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private final VirtualClock clock = new VirtualClock(1_000);
    private final Database db = new Database(clock);
    private final MessageBroker broker = new MessageBroker(clock, 1);

    private Outbox outbox(Outbox.Mode mode) {
        return new Outbox(db, 1, mode);
    }

    private static List<Long> seqsOf(MessageBroker broker, String aggregateId) {
        List<Long> out = new ArrayList<>();
        for (Message m : broker.fetch(0, 0, Integer.MAX_VALUE)) {
            if (m.aggregateId().equals(aggregateId)) {
                out.add(m.aggregateSeq());
            }
        }
        return out;
    }

    @Test
    void bugDualWriteCommitThenCrashLosesTheEvent() throws Exception {
        DualWriteOrderService dual = new DualWriteOrderService(db, broker);
        dual.crashBetweenWrites();
        assertThrows(SimulatedCrashException.class, () -> dual.createCommitThenPublish("o-1", "c-1", 100));
        assertTrue(db.get(OrderService.ORDERS, "o-1") != null, "the order committed");
        assertEquals(0, broker.accepted(), "but no event was ever published: the dual-write bug");

        // the fix: the event commits with the order, so a crash before publishing only delays it
        Database db2 = new Database(clock);
        Outbox ob = new Outbox(db2, 1, Outbox.Mode.POLLING);
        new OrderService(db2, ob, BackPressure.off()).create("o-1", "c-1", 100);
        db2.crash();
        db2.recover();
        MessageBroker b2 = new MessageBroker(clock, 1);
        new PollingRelay("r", ob, b2, RelayConfig.defaults(), 1, PublishObserver.NONE).pollOnce(0);
        assertEquals(1, b2.accepted());
    }

    @Test
    void bugDualWritePublishThenFailedCommitLeavesAPhantomEvent() throws Exception {
        DualWriteOrderService dual = new DualWriteOrderService(db, broker);
        dual.crashBetweenWrites();
        assertThrows(SimulatedCrashException.class, () -> dual.createPublishThenCommit("o-1", "c-1", 100));
        db.recover();
        assertNull(db.get(OrderService.ORDERS, "o-1"), "the order never committed");
        assertEquals(1, broker.accepted(), "yet consumers received OrderCreated: a phantom event");

        // the fix: a crash before the COMMIT record drops the event with the order
        Database db2 = new Database(clock);
        Outbox ob = new Outbox(db2, 1, Outbox.Mode.POLLING);
        db2.crashOnNextCommit(CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD);
        assertThrows(SimulatedCrashException.class,
                () -> new OrderService(db2, ob, BackPressure.off()).create("o-1", "c-1", 100));
        db2.recover();
        assertEquals(0, ob.stats(clock.millis()).rowsPerPartition().get(0));
    }

    @Test
    void bugCursorPollerSkipsARowCommittedLateWithALowerId() {
        Outbox ob = outbox(Outbox.Mode.POLLING);
        Transaction slow = db.begin();
        ob.append(slow, "o-1", 1, "OrderCreated", "{}"); // id 1
        Transaction fast = db.begin();
        ob.append(fast, "o-2", 1, "OrderCreated", "{}"); // id 2
        fast.commit();
        long cursor = 0;
        for (Object v : db.rows(Outbox.TABLE, Outbox.from(0), Outbox.to(0)).values()) {
            cursor = Math.max(cursor, ((OutboxEvent) v).id()); // "SELECT ... WHERE id > :cursor"
        }
        slow.commit();
        long missed = db.rows(Outbox.TABLE, Outbox.from(0), Outbox.to(0)).values().stream()
                .filter(v -> ((OutboxEvent) v).id() <= 2 && ((OutboxEvent) v).eventId().equals("evt-1")).count();
        assertEquals(2, cursor, "the cursor moved past id 1 before id 1 committed");
        assertEquals(1, missed, "so evt-1 is below the cursor forever");

        // the fix: claim by status, not by a high-water id
        PollingRelay relay = new PollingRelay("r", ob, broker, RelayConfig.defaults(), 1, PublishObserver.NONE);
        assertEquals(2, relay.pollOnce(0).markedSent());
    }

    @Test
    void bugPlainSkipLockedReordersEventsOfOneAggregate() {
        Outbox ob = outbox(Outbox.Mode.POLLING);
        OrderService orders = new OrderService(db, ob, BackPressure.off());
        orders.create("o-1", "c-1", 100);
        orders.changeStatus("o-1", "PAID");
        RelayConfig plain = new RelayConfig(1, 5_000, new Backoff(50, 1_000)).unordered();
        PollingRelay x = new PollingRelay("x", ob, broker, plain, 1, PublishObserver.NONE);
        PollingRelay y = new PollingRelay("y", ob, broker, plain, 2, PublishObserver.NONE);
        PollingRelay.Claim cx = x.claim(0);
        PollingRelay.Claim cy = y.claim(0);
        y.complete(y.publish(cy));
        x.complete(x.publish(cx));
        assertEquals(List.of(2L, 1L), seqsOf(broker, "o-1"), "plain SKIP LOCKED: OrderPaid overtook OrderCreated");

        // the fix: a relay may not claim o-1#2 while o-1#1 is claimed by someone else
        MessageBroker b2 = new MessageBroker(clock, 1);
        Database db2 = new Database(clock);
        Outbox ob2 = new Outbox(db2, 1, Outbox.Mode.POLLING);
        OrderService o2 = new OrderService(db2, ob2, BackPressure.off());
        o2.create("o-1", "c-1", 100);
        o2.changeStatus("o-1", "PAID");
        RelayConfig ordered = new RelayConfig(1, 5_000, new Backoff(50, 1_000));
        PollingRelay x2 = new PollingRelay("x", ob2, b2, ordered, 1, PublishObserver.NONE);
        PollingRelay y2 = new PollingRelay("y", ob2, b2, ordered, 2, PublishObserver.NONE);
        PollingRelay.Claim c1 = x2.claim(0);
        assertTrue(y2.claim(0).isEmpty(), "o-1 is blocked behind x's claim");
        x2.complete(x2.publish(c1));
        y2.pollOnce(0);
        assertEquals(List.of(1L, 2L), seqsOf(b2, "o-1"));
    }

    @Test
    void bugMarkSentWithoutFencingWouldOverwriteANewerClaim() {
        Outbox ob = outbox(Outbox.Mode.POLLING);
        new OrderService(db, ob, BackPressure.off()).create("o-1", "c-1", 100);
        RelayConfig cfg = new RelayConfig(10, 1_000, new Backoff(50, 1_000));
        PollingRelay zombie = new PollingRelay("zombie", ob, broker, cfg, 1, PublishObserver.NONE);
        PollingRelay healthy = new PollingRelay("healthy", ob, broker, cfg, 2, PublishObserver.NONE);
        PollingRelay.Claim stale = zombie.claim(0);
        clock.advance(1_500); // the zombie stalls past its lease
        PollingRelay.Claim fresh = healthy.claim(0);
        assertEquals(1, fresh.events().size(), "the expired claim was taken over");
        PollingRelay.Published late = zombie.publish(stale); // the zombie wakes and publishes: a duplicate
        PollingRelay.Completion c = zombie.complete(late);
        assertEquals(1, c.fenced(), "its mark-sent is refused: the row carries the healthy relay's token");
        assertEquals(0, c.markedSent());
        OutboxEvent row = (OutboxEvent) db.get(Outbox.TABLE, Outbox.key(0, 1));
        assertEquals(OutboxEvent.Status.PENDING, row.status(), "still the healthy relay's to finish");
        assertEquals(1, healthy.complete(healthy.publish(fresh)).markedSent());
    }

    @Test
    void bugConsumerWithoutInboxAppliesDuplicates() {
        Outbox ob = outbox(Outbox.Mode.POLLING);
        new OrderService(db, ob, BackPressure.off()).create("o-1", "c-1", 100);
        broker.loseAckEvery(1); // every acknowledgement lost: published, retried, published again
        PollingRelay relay = new PollingRelay("r", ob, broker, RelayConfig.defaults(), 1, PublishObserver.NONE);
        relay.pollOnce(0);
        broker.loseAckEvery(0);
        clock.advance(10_000);
        relay.pollOnce(0);
        assertEquals(1, broker.duplicates());
        NaiveConsumer naive = new NaiveConsumer();
        naive.drain(broker);
        assertEquals(1, naive.duplicateApplies(), "the effect ran twice (two e-mails, two credits)");
        InboxConsumer inbox = new InboxConsumer("c", clock, 3);
        inbox.drain(broker, 4);
        assertEquals(1, inbox.applied());
        assertEquals(1, inbox.duplicatesSkipped());
    }

    @Test
    void bugParkedMessageStuckAfterHandlerFailureDuringDrain() {
        // Found while building the lesson: a parked successor whose handler failed during the
        // drain was never retried, because the redelivered predecessor was a duplicate and
        // duplicates did not drain. Now any delivery of the aggregate retries the drain.
        int[] failuresLeft = {1};
        InboxConsumer consumer = new InboxConsumer("c", clock, 3, (tx, m) -> {
            if (m.aggregateSeq() == 2 && failuresLeft[0]-- > 0) {
                throw new IllegalStateException("transient");
            }
            tx.put(InboxConsumer.VIEW, m.aggregateId(), m.type());
        });
        Message first = new Message("e1", "o-1", 1, "OrderCreated", "{}", 0, 0, "r", 0, 0);
        Message second = new Message("e2", "o-1", 2, "OrderPaid", "{}", 0, 0, "r", 0, 1);
        assertEquals(InboxConsumer.Outcome.PARKED, consumer.handle(second));
        assertEquals(InboxConsumer.Outcome.FAILED, consumer.handle(first), "e1 applied, e2's drain failed");
        assertEquals(1, consumer.parkedNow());
        assertEquals(InboxConsumer.Outcome.DUPLICATE, consumer.handle(first), "redelivery of e1");
        assertEquals(0, consumer.parkedNow(), "and the drain retried e2");
        assertEquals(2, consumer.applied());
    }

    @Test
    void bugInsertThenDeleteInOneTransactionMustStillReachTheLog() {
        Outbox ob = outbox(Outbox.Mode.CDC);
        CdcRelay cdc = new CdcRelay("cdc", ob, broker, "slot", 100, PublishObserver.NONE);
        new OrderService(db, ob, BackPressure.off()).create("o-1", "c-1", 100);
        assertEquals(0, db.count(Outbox.TABLE, "", "\uffff"), "the row is gone from the table");
        assertEquals(1, cdc.step(), "but the log kept the insert, so the event is published");
    }

    @Test
    void bugCdcMustNotPublishUncommittedChanges() {
        Outbox ob = outbox(Outbox.Mode.CDC);
        CdcRelay cdc = new CdcRelay("cdc", ob, broker, "slot", 100, PublishObserver.NONE);
        db.crashOnNextCommit(CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD);
        assertThrows(SimulatedCrashException.class,
                () -> new OrderService(db, ob, BackPressure.off()).create("o-1", "c-1", 100));
        db.recover();
        assertEquals(0, cdc.step(), "the orphaned PUT has no COMMIT record");
        new OrderService(db, ob, BackPressure.off()).create("o-2", "c-2", 100);
        assertEquals(1, cdc.step());
        assertEquals(List.of(1L), seqsOf(broker, "o-2"));
        assertFalse(seqsOf(broker, "o-1").size() > 0);
    }

    @Test
    void bugRetryStormAgainstADownBroker() {
        Outbox ob = outbox(Outbox.Mode.POLLING);
        OrderService orders = new OrderService(db, ob, BackPressure.off());
        for (int i = 0; i < 20; i++) {
            orders.create("o-" + i, "c", 100);
        }
        broker.setDown(true);
        PollingRelay relay = new PollingRelay("r", ob, broker, new RelayConfig(100, 5_000, new Backoff(50, 2_000)), 1,
                PublishObserver.NONE);
        for (int i = 0; i < 1_000; i++) { // poll every 10 ms for 10 s
            relay.pollOnce(0);
            clock.advance(10);
        }
        assertTrue(broker.publishCalls() < 30, "jittered exponential back-off: " + broker.publishCalls()
                + " calls instead of 1,000");
    }

    @Test
    void bugCdcRetryStormAgainstADownBroker() {
        Outbox ob = outbox(Outbox.Mode.CDC);
        CdcRelay cdc = new CdcRelay("cdc", ob, broker, "slot", 100, PublishObserver.NONE, new Backoff(50, 2_000), 1);
        new OrderService(db, ob, BackPressure.off()).create("o-1", "c-1", 100);
        broker.setDown(true);
        for (int i = 0; i < 1_000; i++) { // one step every 10 ms for 10 s
            cdc.step();
            clock.advance(10);
        }
        assertTrue(broker.publishCalls() < 30, "the log-tailing relay backs off too: " + broker.publishCalls()
                + " calls instead of 1,000");
        broker.setDown(false);
        clock.advance(2_000);
        assertEquals(1, cdc.step(), "and publishes once the broker is back");
    }

    @Test
    void bugTwoHeartbeatsAtTheSameMomentGaveOnePartitionToBothRelays() throws Exception {
        // The lease was read first and its version later: a heartbeat committed in between was
        // overwritten by one that never saw it. Two real threads, so one round proves little:
        // the old code failed in a handful of these 4,000.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 4_000; round++) {
                Database shared = new Database(clock);
                PartitionLeases one = new PartitionLeases(shared, 16, 3_000, 3_000);
                PartitionLeases two = new PartitionLeases(shared, 16, 3_000, 3_000);
                one.join("r1");
                two.join("r2");
                CyclicBarrier start = new CyclicBarrier(2);
                Future<List<Integer>> a = pool.submit(() -> {
                    start.await();
                    return one.heartbeat("r1");
                });
                Future<List<Integer>> b = pool.submit(() -> {
                    start.await();
                    return two.heartbeat("r2");
                });
                List<Integer> both = new ArrayList<>(a.get());
                both.retainAll(b.get());
                assertEquals(List.of(), both, "partitions owned by both relays in round " + round);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void bugMarkSentRacingATakeoverOverwroteTheNewClaim() throws Exception {
        // The token was checked without holding the row, so a claim could commit between the
        // check and the write. Two real threads; the old code failed in a handful of rounds.
        Outbox ob = outbox(Outbox.Mode.POLLING);
        AtomicInteger stolen = new AtomicInteger();
        AtomicInteger revived = new AtomicInteger();
        db.addListener((table, key, before, after) -> {
            if (before instanceof OutboxEvent was && after instanceof OutboxEvent is) {
                boolean wasSent = was.status() == OutboxEvent.Status.SENT;
                boolean isSent = is.status() == OutboxEvent.Status.SENT;
                if (isSent && !wasSent && !is.claimToken().equals(was.claimToken())) {
                    stolen.incrementAndGet();
                }
                if (wasSent && !isSent) {
                    revived.incrementAndGet();
                }
            }
        });
        OrderService orders = new OrderService(db, ob, BackPressure.off());
        RelayConfig cfg = new RelayConfig(50, 1_000, new Backoff(1, 1));
        PollingRelay late = new PollingRelay("late", ob, broker, cfg, 1, PublishObserver.NONE);
        PollingRelay next = new PollingRelay("next", ob, broker, cfg, 2, PublishObserver.NONE);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 4_000; round++) {
                for (int i = 0; i < 5; i++) {
                    orders.create("o-" + round + "-" + i, "c", 1);
                }
                PollingRelay.Published p = late.publish(late.claim(0));
                clock.advance(1_000); // the lease has just expired
                CyclicBarrier start = new CyclicBarrier(2);
                Future<PollingRelay.Completion> done = pool.submit(() -> {
                    start.await();
                    return late.complete(p);
                });
                Future<PollingRelay.Claim> taken = pool.submit(() -> {
                    start.await();
                    return next.claim(0);
                });
                done.get();
                PollingRelay.Claim c = taken.get();
                if (!c.isEmpty()) {
                    next.complete(next.publish(c));
                }
                clock.advance(1_000);
                next.pollOnce(0); // rows the claim skipped while they were locked
                assertEquals(0, ob.pendingCount(), "every row is sent in the end");
                ob.cleanup(clock.millis(), 0, 100);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, stolen.get(), "rows marked SENT over another relay's claim");
        assertEquals(0, revived.get(), "SENT rows put back to PENDING by a claim");
    }
}
