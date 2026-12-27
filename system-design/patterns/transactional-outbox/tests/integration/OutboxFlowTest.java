package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.OutboxService;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.order.BackPressureException;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The whole pipeline wired together (orders, outbox, relays, partition leases, broker,
 * inbox consumer) on a virtual clock: a relay dies and its partitions move; the CDC
 * relay crashes after a publish and resumes from its stored position.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OutboxFlowTest {

    private final VirtualClock clock = new VirtualClock(5_000_000);
    private final List<String> logs = new ArrayList<>();

    private OutboxService service(OutboxService.Settings settings) {
        return new OutboxService(settings, clock, new Metrics(), logs::add);
    }

    private void run(OutboxService s, int rounds) {
        for (int i = 0; i < rounds; i++) {
            s.pump();
            clock.advance(100);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> owned(OutboxService s, String relay) {
        for (Object o : (List<Object>) s.stats().get("relays")) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (m.get("relay").equals(relay)) {
                return (List<Integer>) m.get("ownedPartitions");
            }
        }
        throw new AssertionError(relay);
    }

    @Test
    void aDeadRelaysPartitionsMoveAndNoEventIsLost() {
        OutboxService s = service(OutboxService.Settings.defaults());
        run(s, 1);
        assertEquals(List.of(6, 7, 8, 9, 10, 11), owned(s, "relay-2"));
        s.crashRelay("relay-2");
        for (int i = 1; i <= 200; i++) {
            s.orders().create("o-" + i, "c-" + (i % 7), 100 + i);
            if (i % 3 == 0) {
                s.orders().changeStatus("o-" + i, "PAID");
            }
        }
        run(s, 5);
        assertTrue(s.outbox().pendingCount() > 0, "relay-2's partitions wait until its lease runs out");
        clock.advance(3_000);
        run(s, 20);
        assertEquals(0, s.outbox().pendingCount());
        assertEquals(266, s.consumer().applied());
        assertEquals(0, s.consumer().duplicateApplies());
        assertEquals(0, s.consumer().outOfOrderApplies());
        assertEquals(List.of(), owned(s, "relay-2"));
        assertEquals(16, owned(s, "relay-1").size() + owned(s, "relay-3").size());
        assertTrue(logs.stream().anyMatch(l -> l.contains("partitions assigned")));

        s.restartRelay("relay-2");
        run(s, 30); // the others shed above their fair share at their next heartbeat
        assertEquals(16, owned(s, "relay-1").size() + owned(s, "relay-2").size() + owned(s, "relay-3").size());
        // Fair share is ceil(16 / 3) = 6: the two survivors shed down to 6, the newcomer takes the 4 left.
        assertEquals(4, owned(s, "relay-2").size(), "a restarted relay gets partitions back");
    }

    @Test
    void cdcRelayResumesFromItsStoredPositionAfterACrash() {
        OutboxService s = service(OutboxService.Settings.defaults().withMode(Outbox.Mode.CDC));
        for (int i = 1; i <= 50; i++) {
            s.orders().create("o-" + i, "c-1", 100);
        }
        assertEquals(0, s.outbox().pendingCount(), "CDC mode deletes the row in the same transaction");
        s.crashRelay("cdc-1");
        run(s, 1);
        s.restartRelay("cdc-1");
        run(s, 5);
        assertEquals(50, s.broker().distinctEvents());
        assertTrue(s.broker().duplicates() > 0, "the crash replayed what was published but not stored");
        assertEquals(50, s.consumer().applied());
        assertEquals(0, s.consumer().duplicateApplies());
        assertEquals(0L, ((Map<?, ?>) s.stats().get("database")).get("rowsScanned"));
    }

    @Test
    void inCdcModeAnOutageStillShowsInTheBacklogAndStopsNewWrites() {
        Metrics metrics = new Metrics();
        OutboxService s = new OutboxService(OutboxService.Settings.defaults().withMode(Outbox.Mode.CDC)
                .withBackPressure(100, 50), clock, metrics, logs::add);
        s.broker().setDown(true);
        int accepted = 0;
        int refused = 0;
        for (int i = 1; i <= 120; i++) {
            try {
                s.orders().create("o-" + i, "c-1", 100);
                accepted++;
            } catch (BackPressureException e) {
                refused++;
            }
            s.pump();
            clock.advance(100);
        }
        assertEquals(100, accepted, "the empty table must not hide the events waiting in the log");
        assertEquals(20, refused);
        assertEquals(100L, table(s).get("pending"));
        assertEquals(12_000L, table(s).get("oldestPendingAgeMs"));
        assertTrue(metrics.scrape().contains("outbox_oldest_pending_age_seconds 12\n"));
        assertTrue(metrics.scrape().contains("outbox_backpressure_engaged 1\n"));

        s.broker().setDown(false);
        clock.advance(5_000); // past the longest back-off
        run(s, 5);
        assertEquals(0L, table(s).get("pending"));
        assertEquals(100, s.consumer().applied());
        s.orders().create("o-after", "c-1", 100);
    }

    @Test
    void theBackPressureGaugeClearsWithoutANewWrite() {
        Metrics metrics = new Metrics();
        OutboxService s = new OutboxService(OutboxService.Settings.defaults().withBackPressure(3, 1), clock, metrics,
                logs::add);
        s.broker().setDown(true);
        for (int i = 1; i <= 3; i++) {
            s.orders().create("o-" + i, "c-1", 100);
        }
        assertThrows(BackPressureException.class, () -> s.orders().create("o-4", "c-1", 100));
        assertTrue(metrics.scrape().contains("outbox_backpressure_engaged 1\n"));
        s.broker().setDown(false);
        run(s, 3);
        assertEquals(0L, table(s).get("pending"));
        assertTrue(metrics.scrape().contains("outbox_backpressure_engaged 0\n"), "no client wrote since");
        assertEquals(false, table(s).get("backPressureEngaged"));
        assertEquals(1L, table(s).get("writesRefused"), "reading the gauge counts no refusal");
    }

    @Test
    void theConsumersInboxAndLogAreCleanedUpToo() {
        OutboxService s = service(OutboxService.Settings.defaults());
        for (int second = 1; second <= 1_200; second++) { // 20 minutes, one order a second
            s.orders().create("o-" + second, "c-1", 100);
            s.pump();
            clock.advance(1_000);
        }
        assertEquals(1_200, s.consumer().applied());
        int inbox = s.consumer().db().count(InboxConsumer.INBOX, "", "\uffff");
        assertTrue(inbox >= 600 && inbox <= 611, "10 minutes of inbox rows, cleaned every 10 s: " + inbox);
        assertTrue(s.consumer().db().wal().size() < 100, "the log is trimmed: " + s.consumer().db().wal().size());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> table(OutboxService s) {
        return (Map<String, Object>) s.stats().get("outbox");
    }
}
