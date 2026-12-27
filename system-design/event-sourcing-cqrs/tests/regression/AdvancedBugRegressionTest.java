package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.AccountEvent;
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
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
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
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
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

    /** A bank with 1,000 cents in account a, none in b, and a manager that talks to it through {@code network}. */
    private static final class TransferBank {
        final BankApplication app = BankApplication.create(new ManualClock(T0), 0);
        final ManualClock clock = new ManualClock(T0);
        final CheckpointStore checkpoints = new CheckpointStore();
        final Map<String, TransferProcessManager.Transfer> state;
        Function<Command, CommandResult> network = app.commands()::handle;
        TransferProcessManager pm;
        CatchUpSubscription sub;

        TransferBank(Map<String, TransferProcessManager.Transfer> state) {
            this.state = state;
            app.commands().handle(new Command.OpenAccount("a", "Ada"));
            app.commands().handle(new Command.Deposit("a", 1_000));
            app.commands().handle(new Command.OpenAccount("b", "Bob"));
            restart();
        }

        /** A new process: only the state map and the checkpoint survive. */
        void restart() {
            pm = new TransferProcessManager(state, cmd -> network.apply(cmd), clock, 3, Duration.ofMillis(10));
            sub = new CatchUpSubscription("t", app.store(), checkpoints, pm, 1, 3);
        }

        void letTimePass() {
            for (int i = 0; i < 5; i++) {
                clock.advance(Duration.ofSeconds(1));
                pm.tick();
            }
        }

        void settle() {
            for (int i = 0; i < 5; i++) {
                sub.catchUp(100, 10);
                letTimePass();
            }
        }

        long balance(String id) {
            return app.repository().load(id).balanceCents();
        }
    }

    /**
     * Bug: every credit was written but every answer got lost. After three attempts the
     * manager took that for a failure and refunded the source as well: 400 cents were
     * created. Now it cancels the credit at the target first and learns there that the
     * credit exists.
     */
    @Test
    void bugRefundAfterALostCreditAnswerPaidBothAccounts() {
        TransferBank bank = new TransferBank(new HashMap<>());
        bank.network = cmd -> {
            CommandResult written = bank.app.commands().handle(cmd);
            if (cmd instanceof Command.CreditForTransfer) {
                throw new IllegalStateException("the answer got lost");
            }
            return written;
        };
        bank.pm.start("t1", "a", "b", 400);
        bank.sub.poll(4); // positions 1 to 4: the debit is seen, the credit it causes is not
        bank.letTimePass(); // attempts 2 and 3, and giving up
        bank.settle();
        assertEquals(Status.COMPLETED, bank.pm.get("t1").status());
        assertEquals(600, bank.balance("a"));
        assertEquals(400, bank.balance("b"));
    }

    /**
     * Bug: the debit was written, but its answer got lost. {@code start} threw before it had
     * stored the transfer, so nobody credited or refunded the money: 400 cents vanished.
     */
    @Test
    void bugDebitWithoutAnAnswerWasForgottenAndTheMoneyVanished() {
        TransferBank bank = new TransferBank(new HashMap<>());
        int[] lost = {1};
        bank.network = cmd -> {
            CommandResult written = bank.app.commands().handle(cmd);
            if (lost[0]-- > 0) {
                throw new IllegalStateException("the answer got lost");
            }
            return written;
        };
        try {
            bank.pm.start("t1", "a", "b", 400);
        } catch (IllegalStateException theOldBehaviour) {
            // The old manager passed the timeout on and forgot the transfer.
        }
        bank.settle();
        assertEquals(600, bank.balance("a"));
        assertEquals(400, bank.balance("b"));
    }

    /**
     * Bug: the process died after sending the refund and before saving that it had. The
     * restarted manager still read "credit it" in its state, the target was back by then,
     * and both accounts got the money.
     */
    @Test
    void bugCrashBetweenRefundAndSaveSentTheCreditNext() {
        boolean[] targetDown = {true};
        TransferBank bank = new TransferBank(new HashMap<>() {
            @Override
            public TransferProcessManager.Transfer put(String id, TransferProcessManager.Transfer t) {
                if (targetDown[0] && t.status() == Status.COMPENSATING) {
                    throw new Killed();
                }
                return super.put(id, t);
            }
        });
        bank.network = cmd -> {
            if (targetDown[0] && cmd instanceof Command.CreditForTransfer) {
                throw new IllegalStateException("target down");
            }
            return bank.app.commands().handle(cmd);
        };
        bank.pm.start("t1", "a", "b", 400);
        assertThrows(Killed.class, bank::settle);
        assertEquals(1_000, bank.balance("a"), "refunded, but not saved");
        targetDown[0] = false;
        bank.restart();
        bank.pm.tick();
        bank.settle();
        assertEquals(1_000, bank.balance("a"));
        assertEquals(0, bank.balance("b"));
        assertEquals(Status.COMPENSATED, bank.pm.get("t1").status());
    }

    /** The process dies here: an {@code Error}, so that no {@code catch (RuntimeException)} survives it. */
    private static final class Killed extends Error {
        private static final long serialVersionUID = 1L;
    }

    /** Hands every call to a real store; a test overrides the one it wants to watch. */
    private static class WatchedStore implements EventStore {
        final EventStore store;

        WatchedStore(EventStore store) {
            this.store = store;
        }

        @Override
        public List<StoredEvent> append(String streamId, long expectedVersion, List<? extends AccountEvent> events) {
            return store.append(streamId, expectedVersion, events);
        }

        @Override
        public List<StoredEvent> readStream(String streamId, long afterVersion) {
            return store.readStream(streamId, afterVersion);
        }

        @Override
        public List<StoredEvent> readAll(long afterPosition) {
            return store.readAll(afterPosition);
        }

        @Override
        public long headPosition() {
            return store.headPosition();
        }

        @Override
        public long currentVersion(String streamId) {
            return store.currentVersion(streamId);
        }

        @Override
        public void subscribe(Consumer<StoredEvent> listener) {
            store.subscribe(listener);
        }
    }

    private static InMemoryEventStore tenEvents() {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(T0));
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        store.append("b", 0, List.of(new AccountOpened("b", "Bob")));
        store.append("a", 1, List.of(new MoneyDeposited("a", 7)));
        for (int v = 1; v <= 7; v++) {
            store.append("b", v, List.of(new MoneyDeposited("b", 1)));
        }
        return store;
    }

    /**
     * Bug: an append held the store's lock and waited for the projection's, while a rebuild
     * held the projection's lock and waited for the store's. Every command hung for ever. The
     * projection must not hold its own lock when it calls the store.
     */
    @Test
    void bugRebuildAndAppendWaitedForEachOtherForever() {
        AccountSummaryProjection[] projection = new AccountSummaryProjection[1];
        List<String> problems = new ArrayList<>();
        InMemoryEventStore store = tenEvents();
        projection[0] = new AccountSummaryProjection(new WatchedStore(store) {
            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                if (Thread.holdsLock(projection[0])) {
                    problems.add("readAll(" + afterPosition + ") with the projection's lock held");
                }
                return super.readAll(afterPosition);
            }
        });
        projection[0].catchUp();
        projection[0].rebuild();
        store.append("a", 2, List.of(new MoneyDeposited("a", 1)));
        projection[0].accept(store.append("a", 3, List.of(new MoneyDeposited("a", 1))).getFirst()); // a gap
        assertEquals(List.of(), problems);
        assertEquals(12, projection[0].lastPosition());
        assertEquals(9, projection[0].find("a").orElseThrow().balanceCents());
    }

    /**
     * Bug: the rebuild moved the queries to the new projection first and applied the last
     * events afterwards, so a balance a client had already seen went back.
     */
    @Test
    void bugRebuildSwitchedBeforeCatchingUpAndBalancesWentBack() {
        InMemoryEventStore store = tenEvents();
        AccountSummaryProjection live = new AccountSummaryProjection(store);
        live.catchUp();
        SwitchableReadModel model = new SwitchableReadModel(live);
        List<Long> served = new ArrayList<>();
        ProjectionRebuild.run(new WatchedStore(store) {
            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                served.add(model.lastPosition()); // a query while the last events are read
                return super.readAll(afterPosition);
            }
        }, model, 4, 6, () -> { });
        assertEquals(2, model.generation());
        assertTrue(served.stream().allMatch(p -> p == 10), "positions served: " + served);
    }

    /**
     * Bug: a request that waited for its own write kept waiting on the old projection after a
     * switch. That one gets no more events, so the request timed out although the read model
     * had the write.
     */
    @Test
    void bugReaderWaitingDuringASwitchTimedOut() throws Exception {
        InMemoryEventStore store = tenEvents();
        AccountSummaryProjection live = new AccountSummaryProjection(store);
        live.catchUp();
        SwitchableReadModel model = new SwitchableReadModel(live);
        FutureTask<Boolean> reader = new FutureTask<>(() -> model.awaitPosition(11, Duration.ofSeconds(20)));
        Thread thread = new Thread(reader, "waiting-reader");
        thread.start();
        while (thread.getState() != Thread.State.TIMED_WAITING && !reader.isDone()) {
            Thread.onSpinWait();
        }
        ProjectionRebuild.run(store, model, 100, 0, () -> { });
        model.accept(store.append("a", 2, List.of(new MoneyDeposited("a", 1))).getFirst());
        assertTrue(reader.get(60, TimeUnit.SECONDS), "the write is in the read model");
    }

    /**
     * Bug: the subscription parked a poison event and moved on, but the projection took the
     * missing position for a gap, read the poison event from the store again and failed
     * again. Every later event was parked too, and the read model stood still for everyone.
     */
    @Test
    void bugParkedEventBlockedTheProjectionBehindIt() {
        InMemoryEventStore store = tenEvents();
        // A projection that cannot digest position 3, however it gets it.
        AccountSummaryProjection projection = new AccountSummaryProjection(new WatchedStore(store) {
            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                if (afterPosition < 3) {
                    throw new IllegalStateException("bug on position 3");
                }
                return super.readAll(afterPosition);
            }
        });
        CatchUpSubscription sub = new CatchUpSubscription("p", store, new CheckpointStore(), e -> {
            if (e.globalPosition() == 3) {
                throw new IllegalStateException("bug on position 3");
            }
            projection.accept(e);
        }, 1, 3, projection::skip);
        for (int i = 0; i < 40; i++) {
            sub.poll(100);
        }
        assertEquals(List.of(3L), sub.parked().stream().map(StoredEvent::globalPosition).toList());
        assertEquals(10, projection.lastPosition());
        assertEquals(7, projection.find("b").orElseThrow().balanceCents(), "the other account is right");
        assertEquals(0, projection.find("a").orElseThrow().balanceCents(), "only this row misses the deposit");
    }
}
