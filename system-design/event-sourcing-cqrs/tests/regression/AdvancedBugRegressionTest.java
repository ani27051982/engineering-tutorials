package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.projection.ProjectionRebuild;
import com.tutorials.eventsourcing.projection.SwitchableReadModel;
import com.tutorials.eventsourcing.saga.TransferProcessManager;
import com.tutorials.eventsourcing.saga.TransferProcessManager.Status;
import com.tutorials.eventsourcing.serialization.EventSerializer;
import com.tutorials.eventsourcing.serialization.SerializedEvent;
import com.tutorials.eventsourcing.snapshot.Snapshot;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the "running it at scale" part of the lesson. Each test is one
 * bug that is easy to write and hard to notice.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class AdvancedBugRegressionTest {

    private static final Instant T0 = Instant.EPOCH;

    /**
     * Bug: a subscriber read every event the partitions had written, including ones
     * whose position was reserved but not yet published, and checkpointed past a hole.
     * The event that filled the hole was never delivered.
     */
    @Test
    void bugSubscriberThatReadPastTheWatermarkSkippedAnEventForever() {
        PartitionedEventStore store = new PartitionedEventStore(new ManualClock(T0), 4);
        var slow = store.beginAppend("acc-ada", 0, List.of(new AccountOpened("acc-ada", "Ada")));
        store.append("acc-bob", 0, List.of(new AccountOpened("acc-bob", "Bob")));
        assertEquals(1, slow.events().getFirst().globalPosition());
        List<Long> seen = new ArrayList<>();
        CatchUpSubscription sub = new CatchUpSubscription("s", store, new CheckpointStore(),
                e -> seen.add(e.globalPosition()), 1, 3);
        assertEquals(List.of(2L), store.readAllIgnoringWatermark(0).stream().map(StoredEvent::globalPosition)
                .toList(), "what the buggy reader saw, and then checkpointed 2");
        assertEquals(0, sub.poll(10), "position 1 is a hole, so nothing after it is visible yet");
        assertEquals(0, sub.position());
        slow.publish();
        sub.poll(10);
        assertEquals(List.of(1L, 2L), seen);
    }

    /**
     * Bug: the worker crashed after writing rows but before saving its checkpoint.
     * Redelivery applied the same deposits again.
     */
    @Test
    void bugWorkerCrashBetweenRowWriteAndCheckpointDoubleCounted() {
        BankApplication app = BankApplication.create(new ManualClock(T0), 0);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        for (int i = 0; i < 5; i++) {
            app.commands().handle(new Command.Deposit("a", 100));
        }
        CheckpointStore checkpoints = new CheckpointStore();
        AccountSummaryProjection rows = new AccountSummaryProjection(app.store());
        new CatchUpSubscription("p", app.store(), checkpoints, rows, 4, 3).poll(100);
        assertEquals(4, checkpoints.load("p"), "position 6 was applied, the checkpoint says 4");
        rows.resumeFrom(checkpoints.load("p"));
        new CatchUpSubscription("p", app.store(), checkpoints, rows, 4, 3).poll(100);
        assertEquals(500, rows.find("a").orElseThrow().balanceCents());
        assertEquals(2, rows.skippedDuplicates());
    }

    /** Bug: the upcaster parsed "0.29" as a double and stored 28 cents. */
    @Test
    void bugUpcasterParsedEurosAsDoubleAndLostACent() {
        assertEquals(28, (long) (Double.parseDouble("0.29") * 100), "what the bug did");
        MoneyDeposited d = (MoneyDeposited) EventSerializer.standard()
                .deserialize(new SerializedEvent("MoneyDeposited", 1, "{\"account\":\"a\",\"amount\":\"0.29\"}"));
        assertEquals(29, d.amountCents());
    }

    /**
     * Bug: the snapshot kept the balance but not the set of transfer ids already
     * applied. After a snapshot, a redelivered credit command paid a second time.
     */
    @Test
    void bugSnapshotWithoutTransferRefsLetARedeliveredCreditPayTwice() {
        BankApplication app = BankApplication.create(new ManualClock(T0), 2);
        app.commands().handle(new Command.OpenAccount("b", "Bob"));
        app.commands().handle(new Command.CreditForTransfer("b", "t1", "a", 300));
        Snapshot snapshot = app.snapshots().latest("b").orElseThrow();
        assertTrue(snapshot.transferRefs().contains("credit:t1"));
        BankAccount restored = BankAccount.fromSnapshot(snapshot);
        assertTrue(restored.creditForTransfer("t1", "a", 300).isEmpty());
        app.commands().handle(new Command.CreditForTransfer("b", "t1", "a", 300));
        assertEquals(300, app.repository().load("b").balanceCents());
    }

    /**
     * Bug: the credit call timed out after the account had already applied it, and the
     * retry paid again. The account now de-duplicates by transfer id.
     */
    @Test
    void bugCreditThatTimedOutAfterSucceedingWasPaidTwiceOnRetry() {
        BankApplication app = BankApplication.create(new ManualClock(T0), 0);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        app.commands().handle(new Command.Deposit("a", 1_000));
        app.commands().handle(new Command.OpenAccount("b", "Bob"));
        ManualClock clock = new ManualClock(T0);
        boolean[] timedOutOnce = {false};
        TransferProcessManager pm = new TransferProcessManager(new HashMap<>(), cmd -> {
            var result = app.commands().handle(cmd);
            if (cmd instanceof Command.CreditForTransfer && !timedOutOnce[0]) {
                timedOutOnce[0] = true;
                throw new IllegalStateException("timeout after the credit was written");
            }
            return result;
        }, clock, 3, Duration.ofMillis(10));
        CatchUpSubscription sub = new CatchUpSubscription("t", app.store(), new CheckpointStore(), pm, 1, 3);
        pm.start("t1", "a", "b", 400);
        sub.poll(1); // debit seen: credit written, then "times out"
        clock.advance(Duration.ofMillis(10));
        pm.tick(); // retry: a no-op at the account
        sub.catchUp(100, 10);
        assertEquals(Status.COMPLETED, pm.get("t1").status());
        assertEquals(400, app.repository().load("b").balanceCents());
        assertEquals(1, app.store().readStream("b").stream().filter(e -> e.event() instanceof TransferCredited).count());
    }

    /**
     * Bug: a rebuild cleared the live read model and replayed into it, so queries during
     * the replay saw balances that were half rebuilt. The rebuild now fills a second
     * projection and switches only when it has caught up.
     */
    @Test
    void bugRebuildingInPlaceServedPartialBalancesDuringTheReplay() {
        BankApplication app = BankApplication.create(new ManualClock(T0), 0);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        for (int i = 0; i < 50; i++) {
            app.commands().handle(new Command.Deposit("a", 10));
        }
        AccountSummaryProjection live = new AccountSummaryProjection(app.store());
        live.catchUp();
        SwitchableReadModel model = new SwitchableReadModel(live);
        List<Long> served = new ArrayList<>();
        ProjectionRebuild.run(app.store(), model, 10, 0,
                () -> served.add(model.find("a").orElseThrow().balanceCents()));
        assertFalse(served.isEmpty());
        assertTrue(served.stream().allMatch(b -> b == 500), "every answer during the rebuild was complete: " + served);
        assertEquals(500, model.find("a").orElseThrow().balanceCents());
        assertEquals(2, model.generation());
    }

    /**
     * Bug: a rebalance changed the routing table but did not copy the streams, so
     * accounts on moved slots looked brand new (version 0) and could be opened again.
     */
    @Test
    void bugStreamsMovedByARebalanceLostTheirHistory() {
        PartitionedEventStore store = new PartitionedEventStore(new ManualClock(T0), 4);
        Map<String, Integer> before = new HashMap<>();
        for (int i = 0; i < 500; i++) {
            String id = "acc-" + i;
            store.append(id, 0, List.of(new AccountOpened(id, "o"), new MoneyDeposited(id, i + 1)));
            before.put(id, store.partitionOf(id));
        }
        long head = store.headPosition();
        var r = store.rebalance(5);
        assertTrue(r.streamsMoved() > 0);
        int moved = 0;
        for (int i = 0; i < 500; i++) {
            String id = "acc-" + i;
            moved += before.get(id) != store.partitionOf(id) ? 1 : 0;
            assertEquals(2, store.currentVersion(id), id);
            assertEquals(i + 1L, ((MoneyDeposited) store.readStream(id).get(1).event()).amountCents());
        }
        assertEquals(r.streamsMoved(), moved);
        assertEquals(head, store.headPosition(), "global positions are not rewritten");
        assertEquals(1_000, store.readAll(0).size());
    }
}
