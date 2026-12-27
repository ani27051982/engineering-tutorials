package regression;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.ScaledBankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.loadtest.CommandSimulation;
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.projection.ProjectionRebuild;
import com.tutorials.eventsourcing.saga.TransferProcessManager;
import com.tutorials.eventsourcing.serialization.EventSerializer;
import com.tutorials.eventsourcing.serialization.SerializedEvent;
import com.tutorials.eventsourcing.store.PartitionMap;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Deterministic scenarios of the "running it at scale" material, written to
 * {@code tests/regression/golden/} next to the five examples' files (they are registered
 * in {@link GoldenScenarios#all()}). The scaling diagram and the README tables read these
 * files.
 *
 * @author Animesh Kumar Dubey
 */
final class AdvancedGoldenScenarios {

    private static final Instant START = GoldenScenarios.START;

    private AdvancedGoldenScenarios() {
    }

    /** @return scenario name to a supplier of its JSON-able output */
    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> scenarios = new LinkedHashMap<>();
        scenarios.put("partitioning", AdvancedGoldenScenarios::partitioning);
        scenarios.put("subscriptions", AdvancedGoldenScenarios::subscriptions);
        scenarios.put("schema_evolution", AdvancedGoldenScenarios::schemaEvolution);
        scenarios.put("consistency", AdvancedGoldenScenarios::consistency);
        scenarios.put("saga", AdvancedGoldenScenarios::saga);
        scenarios.put("load_test", AdvancedGoldenScenarios::loadTest);
        return scenarios;
    }

    /** Routing, rebalancing (slots versus hash mod N) and the publish watermark. */
    static Object partitioning() {
        Map<String, Object> out = new LinkedHashMap<>();
        PartitionMap four = PartitionMap.of(4);
        Map<String, Object> routing = new LinkedHashMap<>();
        for (String id : List.of("acc-ada", "acc-bob", "acc-cy", "acc-dee", "acc-eve", "acc-fay")) {
            routing.put(id, Map.of("slot", PartitionMap.slotOf(id), "partition", four.partitionOf(id)));
        }
        out.put("routing4", routing);

        List<Map<String, Object>> rebalances = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(String.format("acc-%05d", i));
        }
        for (int[] step : new int[][] {{4, 5}, {4, 8}, {16, 17}}) {
            PartitionedEventStore store = new PartitionedEventStore(new ManualClock(START), step[0]);
            for (String id : ids) {
                store.append(id, 0, List.of(new AccountOpened(id, "o")));
            }
            PartitionedEventStore.Rebalance r = store.rebalance(step[1]);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", step[0]);
            row.put("to", step[1]);
            row.put("streams", r.streams());
            row.put("slotsMoved", r.slotsMoved());
            row.put("streamsMovedWithSlots", r.streamsMoved());
            row.put("streamsMovedWithHashModN", PartitionMap.movedByModulo(ids, step[0], step[1]));
            row.put("eventsPerPartitionAfter", Arrays.stream(store.eventsPerPartition()).boxed().toList());
            rebalances.add(row);
        }
        out.put("rebalance", rebalances);

        // The watermark: an append that reserved position 1 publishes after position 2.
        PartitionedEventStore store = new PartitionedEventStore(new ManualClock(START), 4);
        List<String> steps = new ArrayList<>();
        PartitionedEventStore.PendingPublish slow = store.beginAppend("acc-ada", 0,
                List.of(new AccountOpened("acc-ada", "Ada")));
        steps.add("acc-ada (partition " + store.partitionOf("acc-ada") + ") reserves position "
                + slow.events().getFirst().globalPosition() + ", not published yet");
        StoredEvent fast = store.append("acc-bob", 0, List.of(new AccountOpened("acc-bob", "Bob"))).getFirst();
        steps.add("acc-bob (partition " + store.partitionOf("acc-bob") + ") appends position "
                + fast.globalPosition() + " and publishes it");
        steps.add("watermark " + store.headPosition() + ": readAll(0) returns " + positions(store.readAll(0)));
        List<StoredEvent> naive = store.readAllIgnoringWatermark(0);
        long naiveCheckpoint = naive.getLast().globalPosition();
        steps.add("a reader ignoring the watermark sees " + positions(naive) + " and checkpoints " + naiveCheckpoint);
        slow.publish();
        steps.add("acc-ada publishes: watermark " + store.headPosition() + ", readAll(0) returns "
                + positions(store.readAll(0)));
        steps.add("the naive reader continues after " + naiveCheckpoint + ": "
                + positions(store.readAllIgnoringWatermark(naiveCheckpoint)) + ", so position 1 is never read");
        out.put("watermark", steps);
        return out;
    }

    private static List<Long> positions(List<StoredEvent> events) {
        return events.stream().map(StoredEvent::globalPosition).toList();
    }

    /** Checkpoints, redelivery after a crash, idempotent rows and a parked poison event. */
    static Object subscriptions() {
        Map<String, Object> out = new LinkedHashMap<>();
        BankApplication app = BankApplication.create(new ManualClock(START, Duration.ofSeconds(1)), 0);
        app.commands().handle(new Command.OpenAccount("acc", "Ada"));
        for (int i = 1; i <= 9; i++) {
            app.commands().handle(new Command.Deposit("acc", 100L * i));
        }
        CheckpointStore checkpoints = new CheckpointStore();
        AccountSummaryProjection projection = new AccountSummaryProjection(app.store());
        long[] naiveTotal = {0};
        CatchUpSubscription first = new CatchUpSubscription("summary", app.store(), checkpoints, e -> {
            projection.accept(e);
            if (e.event() instanceof MoneyDeposited d) {
                naiveTotal[0] += d.amountCents();
            }
        }, 4, 3);
        int handled = first.poll(100);
        Map<String, Object> beforeCrash = new LinkedHashMap<>();
        beforeCrash.put("handled", handled);
        beforeCrash.put("inMemoryPosition", first.position());
        beforeCrash.put("savedCheckpoint", checkpoints.load("summary"));
        beforeCrash.put("balance", projection.find("acc").orElseThrow().balanceCents());
        beforeCrash.put("naiveTotal", naiveTotal[0]);
        out.put("beforeCrash", beforeCrash);

        // Crash: the worker's memory is gone, the rows and the saved checkpoint survive.
        projection.resumeFrom(checkpoints.load("summary"));
        CatchUpSubscription restarted = new CatchUpSubscription("summary", app.store(), checkpoints, e -> {
            projection.accept(e);
            if (e.event() instanceof MoneyDeposited d) {
                naiveTotal[0] += d.amountCents();
            }
        }, 4, 3);
        Map<String, Object> afterRestart = new LinkedHashMap<>();
        afterRestart.put("startsAt", restarted.position());
        afterRestart.put("redelivered", restarted.poll(100));
        afterRestart.put("balance", projection.find("acc").orElseThrow().balanceCents());
        afterRestart.put("skippedByRowVersion", projection.skippedDuplicates());
        afterRestart.put("naiveTotal", naiveTotal[0]);
        afterRestart.put("correctTotal", projection.totalDepositedCents());
        out.put("afterRestart", afterRestart);

        // A poison event: the handler fails on position 4 every time.
        CatchUpSubscription poisoned = new CatchUpSubscription("poisoned", app.store(), new CheckpointStore(), e -> {
            if (e.globalPosition() == 4) {
                throw new IllegalStateException("cannot handle position 4");
            }
        }, 1, 3);
        List<Integer> polls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            polls.add(poisoned.poll(100));
        }
        Map<String, Object> poison = new LinkedHashMap<>();
        poison.put("handledPerPoll", polls);
        poison.put("parkedPositions", poisoned.parked().stream().map(StoredEvent::globalPosition).toList());
        poison.put("finalPosition", poisoned.position());
        out.put("poisonEvent", poison);
        return out;
    }

    /** Old stored events of every schema version, upcast and replayed. */
    static Object schemaEvolution() {
        EventSerializer serializer = EventSerializer.standard();
        List<SerializedEvent> legacy = legacyStream();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<AccountEvent> events = new ArrayList<>();
        for (SerializedEvent stored : legacy) {
            AccountEvent event = serializer.deserialize(stored);
            events.add(event);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", stored.type());
            row.put("storedVersion", stored.schemaVersion());
            row.put("storedJson", stored.json());
            row.put("currentJson", serializer.serialize(event).json());
            rows.add(row);
        }
        BankAccount replayed = BankAccount.replay("acc-old", events);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentVersions", new java.util.TreeMap<>(EventSerializer.currentVersions()));
        out.put("events", rows);
        out.put("upcastSteps", serializer.upcastsApplied());
        out.put("replayedBalanceCents", replayed.balanceCents());
        out.put("replayedOwner", replayed.owner());
        return out;
    }

    /** A stream written over three years: every schema version that ever existed. */
    static List<SerializedEvent> legacyStream() {
        return List.of(
                new SerializedEvent("AccountOpened", 1, "{\"id\":\"acc-old\",\"name\":\"Ada\"}"),
                new SerializedEvent("MoneyDeposited", 1, "{\"account\":\"acc-old\",\"amount\":\"12.50\"}"),
                new SerializedEvent("MoneyDeposited", 1, "{\"account\":\"acc-old\",\"amount\":\"0.29\"}"),
                new SerializedEvent("MoneyDeposited", 2, "{\"account\":\"acc-old\",\"amountCents\":1000}"),
                new SerializedEvent("MoneyWithdrawn", 1, "{\"accountId\":\"acc-old\",\"amountCents\":479}"),
                new SerializedEvent("MoneyDeposited", 3, "{\"accountId\":\"acc-old\",\"amountCents\":5}"));
    }

    /** Stale read versus read-your-writes, and a rebuild that switches while writes continue. */
    static Object consistency() {
        Map<String, Object> out = new LinkedHashMap<>();
        ScaledBankApplication app = ScaledBankApplication.create(new ManualClock(START, Duration.ofSeconds(1)), 0, 4);
        app.commands().handle(new Command.OpenAccount("acc", "Ada"));
        app.commands().handle(new Command.Deposit("acc", 1_000));
        app.pumpProjection(100);
        CommandResult write = app.commands().handle(new Command.Deposit("acc", 500));
        long position = write.events().getLast().globalPosition();
        List<String> steps = new ArrayList<>();
        steps.add("deposit 500 committed at position " + position + ", version " + write.newVersion());
        AccountSummary stale = app.readModel().find("acc").orElseThrow();
        steps.add("plain read (eventual): balance " + stale.balanceCents() + ", version " + stale.version()
                + ", read model at position " + app.readModel().lastPosition() + " (stale)");
        boolean reached;
        try {
            reached = app.readModel().awaitPosition(position, Duration.ZERO);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        steps.add("read-your-writes with minPosition " + position + " and the worker stopped: "
                + (reached ? "reached" : "timed out (HTTP 504), never stale"));
        app.pumpProjection(100);
        AccountSummary fresh = app.readModel().find("acc").orElseThrow();
        steps.add("worker applies the event: balance " + fresh.balanceCents() + ", version " + fresh.version()
                + ", read model at position " + app.readModel().lastPosition());
        out.put("readYourWrites", steps);

        // Rebuild: 300 more commands exist, 5 arrive during every replay batch.
        for (int i = 0; i < 300; i++) {
            app.commands().handle(new Command.Deposit("acc", 1));
        }
        app.pumpProjection(10_000);
        long balanceBefore = app.readModel().find("acc").orElseThrow().balanceCents();
        int[] live = {0};
        ProjectionRebuild.Result r = ProjectionRebuild.run(app.store(), app.readModel(), 50, 10, () -> {
            for (int i = 0; i < 5; i++) {
                app.commands().handle(new Command.Deposit("acc", 1));
                live[0]++;
            }
            app.pumpProjection(10_000); // the old read model keeps serving and following
        });
        Map<String, Object> rebuild = new LinkedHashMap<>();
        rebuild.put("headAtStart", r.headAtStart());
        rebuild.put("batches", r.batches());
        rebuild.put("eventsReplayed", r.eventsReplayed());
        rebuild.put("liveCommandsDuringRebuild", live[0]);
        rebuild.put("switchedAtPosition", r.switchedAtPosition());
        rebuild.put("finalPosition", r.finalPosition());
        rebuild.put("storeHead", app.store().headPosition());
        rebuild.put("balanceBeforeRebuild", balanceBefore);
        rebuild.put("balanceAfterSwitch", app.readModel().find("acc").orElseThrow().balanceCents());
        rebuild.put("readModelGeneration", app.readModel().generation());
        out.put("rebuild", rebuild);
        return out;
    }

    /** Transfers between two aggregates: completed, compensated, failed and retried. */
    static Object saga() {
        BankApplication app = BankApplication.create(new ManualClock(START, Duration.ofSeconds(1)), 3);
        var c = app.commands();
        c.handle(new Command.OpenAccount("acc-ada", "Ada"));
        c.handle(new Command.Deposit("acc-ada", 10_000));
        c.handle(new Command.OpenAccount("acc-bob", "Bob"));
        // Transient credit failures (a timeout of the target's partition) per transfer.
        Map<String, Integer> timeouts = new HashMap<>(Map.of("t4", 2, "t5", 3));
        Function<Command, CommandResult> flaky = cmd -> {
            if (cmd instanceof Command.CreditForTransfer credit && timeouts.getOrDefault(credit.transferId(), 0) > 0) {
                timeouts.merge(credit.transferId(), -1, Integer::sum);
                throw new IllegalStateException("timeout");
            }
            return c.handle(cmd);
        };
        ManualClock pmClock = new ManualClock(START);
        Map<String, TransferProcessManager.Transfer> state = new ConcurrentHashMap<>();
        TransferProcessManager pm = new TransferProcessManager(state, flaky, pmClock, 3, Duration.ofMillis(100));
        CatchUpSubscription sub = new CatchUpSubscription("transfers", app.store(), new CheckpointStore(), pm, 10, 3);
        pm.start("t1", "acc-ada", "acc-bob", 2_500);
        pm.start("t2", "acc-ada", "acc-ghost", 1_000);
        pm.start("t3", "acc-bob", "acc-ada", 99_999);
        pm.start("t4", "acc-ada", "acc-bob", 300);
        pm.start("t5", "acc-ada", "acc-bob", 700);
        for (int round = 0; round < 6; round++) {
            sub.poll(100);
            pmClock.advance(Duration.ofMillis(400));
            pm.tick();
        }
        sub.poll(100);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> statuses = new LinkedHashMap<>();
        for (String id : List.of("t1", "t2", "t3", "t4", "t5")) {
            TransferProcessManager.Transfer t = pm.get(id);
            statuses.put(id, t.status() + (t.reason() == null ? "" : " (" + t.reason() + ")"));
        }
        out.put("statuses", statuses);
        out.put("balances", Map.of(
                "acc-ada", app.projection().find("acc-ada").orElseThrow().balanceCents(),
                "acc-bob", app.projection().find("acc-bob").orElseThrow().balanceCents()));
        List<Map<String, Object>> transferEvents = new ArrayList<>();
        for (StoredEvent e : app.store().readAll(0)) {
            if (e.event().type().startsWith("Transfer")) {
                transferEvents.add(BankHttpServer.eventJson(e));
            }
        }
        out.put("transferEvents", transferEvents);
        out.put("journal", pm.journal());
        // Redelivery: replay every event into the manager again; nothing may move.
        long before = app.store().headPosition();
        app.store().readAll(0).forEach(pm);
        out.put("eventsWrittenByFullRedelivery", app.store().headPosition() - before);
        // Recovery: the state table is lost, a new manager reads the log from position 0.
        TransferProcessManager recovered = new TransferProcessManager(new ConcurrentHashMap<>(), flaky, pmClock, 3,
                Duration.ofMillis(100));
        new CatchUpSubscription("transfers", app.store(), new CheckpointStore(), recovered, 10, 3).catchUp(100, 10);
        Map<String, Object> recovery = new LinkedHashMap<>();
        for (String id : List.of("t1", "t2", "t3", "t4", "t5")) {
            TransferProcessManager.Transfer t = recovered.get(id);
            recovery.put(id, t == null ? "unknown: its debit was never written" : t.equals(pm.get(id))
                    ? "same as before" : t.toString());
        }
        out.put("recoveredFromTheLog", recovery);
        out.put("eventsWrittenByRecovery", app.store().headPosition() - before);
        out.put("moneyConserved", app.projection().find("acc-ada").orElseThrow().balanceCents()
                + app.projection().find("acc-bob").orElseThrow().balanceCents() == 10_000);
        return out;
    }

    /** The load-test simulation's workload and results. */
    static Object loadTest() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workload", CommandSimulation.Workload.standard());
        out.put("results", CommandSimulation.runAll());
        return out;
    }
}
