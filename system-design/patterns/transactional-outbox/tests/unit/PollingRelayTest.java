package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.relay.PollingRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.RelayConfig;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The polling publisher: claims with SKIP LOCKED and leases, per-aggregate order, fencing,
 * back-off, dead letters.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PollingRelayTest {

    private final VirtualClock clock = new VirtualClock(1_000);
    private final Database db = new Database(clock);
    private final Outbox outbox = new Outbox(db, 1, Outbox.Mode.POLLING);
    private final OrderService orders = new OrderService(db, outbox, BackPressure.off());
    private final MessageBroker broker = new MessageBroker(clock, 1);
    private final List<Long> lags = new ArrayList<>();
    private final RelayConfig cfg = new RelayConfig(10, 1_000, new Backoff(50, 1_000));

    private PollingRelay relay(String id) {
        return new PollingRelay(id, outbox, broker, cfg, id.hashCode(), m -> lags.add(m.publishedAtMs()
                - m.createdAtMs()));
    }

    private List<String> published() {
        List<String> out = new ArrayList<>();
        for (Message m : broker.fetch(0, 0, Integer.MAX_VALUE)) {
            out.add(m.aggregateId() + "#" + m.aggregateSeq());
        }
        return out;
    }

    @Test
    void publishesInIdOrderAndMarksSent() {
        orders.create("o-1", "c", 1);
        orders.create("o-2", "c", 1);
        orders.changeStatus("o-1", "PAID");
        clock.advance(30);
        PollingRelay.Completion c = relay("r1").pollOnce(0);
        assertEquals(3, c.markedSent());
        assertEquals(List.of("o-1#1", "o-2#1", "o-1#2"), published());
        assertEquals(0, outbox.pendingCount());
        assertEquals(List.of(30L, 30L, 30L), lags, "publish lag = publish time - commit time");
        OutboxEvent row = (OutboxEvent) db.get(Outbox.TABLE, Outbox.key(0, 1));
        assertEquals(OutboxEvent.Status.SENT, row.status());
        assertEquals(1_030, row.sentAtMs());
    }

    @Test
    void aSecondRelaySkipsLockedRowsAndTheAggregatesBehindThem() {
        orders.create("o-1", "c", 1);
        orders.create("o-2", "c", 1);
        orders.changeStatus("o-1", "PAID");
        Transaction claimInFlight = db.begin();
        assertTrue(claimInFlight.tryLock(Outbox.TABLE, Outbox.key(0, 2)));
        PollingRelay.Claim c = relay("r1").claim(0);
        claimInFlight.abort();
        List<String> got = new ArrayList<>();
        c.events().forEach(e -> got.add(e.eventId()));
        assertEquals(List.of("evt-1", "evt-3"), got, "evt-2 is locked: skipped, not waited for");
        assertEquals(3, c.rowsScanned());
    }

    @Test
    void anAggregateWithAClaimedHeadIsNotClaimedByAnotherRelay() {
        orders.create("o-1", "c", 1);
        orders.changeStatus("o-1", "PAID");
        orders.create("o-2", "c", 1);
        PollingRelay a = new PollingRelay("a", outbox, broker, new RelayConfig(1, 1_000, new Backoff(50, 1_000)), 1,
                PublishObserver.NONE);
        PollingRelay.Claim first = a.claim(0);
        PollingRelay.Claim second = relay("b").claim(0);
        assertEquals("evt-1", first.events().get(0).eventId());
        assertEquals(1, second.events().size());
        assertEquals("evt-3", second.events().get(0).eventId(), "o-1#2 waits behind a's claim on o-1#1");
    }

    @Test
    void expiredLeasesAreTakenOverAndTheLateMarkIsFenced() {
        orders.create("o-1", "c", 1);
        PollingRelay a = relay("a");
        PollingRelay b = relay("b");
        a.crashAfterNextPublish();
        PollingRelay.Claim ca = a.claim(0);
        PollingRelay.Published pa = a.publish(ca);
        assertThrows(SimulatedCrashException.class, () -> a.complete(pa));
        assertTrue(a.isCrashed());
        assertTrue(b.claim(0).isEmpty(), "still leased to the crashed relay");
        clock.advance(1_000);
        assertEquals(1, b.pollOnce(0).markedSent());
        assertEquals(1, broker.duplicates(), "at least once: published by both");
        a.restart();
        assertEquals(1, a.complete(pa).fenced(), "a's old claim no longer owns the row");
    }

    @Test
    void aDownBrokerBacksOffThePartitionAndTheRow() {
        orders.create("o-1", "c", 1);
        broker.setDown(true);
        PollingRelay r = relay("r");
        PollingRelay.Completion c = r.pollOnce(0);
        assertEquals(1, c.retried());
        OutboxEvent row = (OutboxEvent) db.get(Outbox.TABLE, Outbox.key(0, 1));
        assertEquals(1, row.attempts());
        assertTrue(row.nextAttemptAtMs() > clock.millis());
        assertTrue(r.claim(0).paused(), "the partition backs off too: no query at all");
        broker.setDown(false);
        clock.advance(1_000);
        assertEquals(1, r.pollOnce(0).markedSent());
    }

    @Test
    void aMessageTheBrokerRefusesGoesToTheDeadLetterTableAndAMarkerTakesItsPlace() {
        broker.setMaxPayloadBytes(150);
        orders.create("o-1", "c-" + "x".repeat(200), 1);
        orders.changeStatus("o-1", "CANCELLED");
        orders.create("o-2", "c", 1);
        PollingRelay r = relay("r");
        PollingRelay.Completion first = r.pollOnce(0);
        assertEquals(1, first.deadLettered());
        assertEquals(1, first.released(), "o-1#2 must not overtake o-1#1");
        assertEquals(1, first.markedSent());
        assertEquals(1, outbox.deadLetteredCount());
        // The cancel event carries the same oversized customer id, so it is refused too:
        // its marker goes out on the next poll, still behind o-1#1's marker.
        assertEquals(1, r.pollOnce(0).deadLettered());
        r.pollOnce(0);
        assertEquals(List.of("o-2#1", "o-1#1", "o-1#2"), published());
        assertEquals(2, outbox.deadLetteredCount());
        assertEquals(OutboxEvent.DEAD_LETTERED, broker.fetch(0, 1, 1).get(0).type());
        assertEquals(0, outbox.pendingCount());
    }

    @Test
    void retryableFailureStopsTheBatchAndReleasesTheRest() {
        for (int i = 1; i <= 4; i++) {
            orders.create("o-" + i, "c", 1);
        }
        broker.loseAckEvery(2);
        PollingRelay.Completion c = relay("r").pollOnce(0);
        assertEquals(1, c.markedSent());
        assertEquals(1, c.retried(), "the second publish timed out (stored, ack lost)");
        assertEquals(2, c.released());
        assertEquals(2, broker.accepted());
    }

    @Test
    void aRowAnotherRelayIsClaimingRightNowIsNotMarkedSent() {
        orders.create("o-1", "c", 1);
        PollingRelay late = relay("late");
        PollingRelay.Published p = late.publish(late.claim(0));
        clock.advance(1_000); // its lease is over
        Transaction takeover = db.begin(); // another relay's claim query holds the row lock
        assertTrue(takeover.tryLock(Outbox.TABLE, Outbox.key(0, 1)));
        PollingRelay.Completion c = late.complete(p);
        takeover.abort();
        assertEquals(1, c.fenced(), "the token still matches, but the row is being taken over");
        assertEquals(0, c.markedSent());
        assertEquals(1, outbox.pendingCount());
    }

    @Test
    void thePayloadLimitCountsBytesNotCharacters() {
        broker.setMaxPayloadBytes(100);
        String accents = "\u00e9".repeat(60); // 60 characters, 120 bytes in UTF-8
        PublishException e = assertThrows(PublishException.class,
                () -> broker.publish(Message.of("e-1", "o-1", 1, "OrderCreated", accents, 0, "r")));
        assertFalse(e.retryable());
    }
}
