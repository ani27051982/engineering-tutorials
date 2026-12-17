package regression;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest}
 * recomputes it and compares. Everything is deterministic: the clock is a
 * {@link ManualClock} that ticks one second per event, and nothing is random.
 *
 * <p>The event stream file doubles as a format check: if a refactoring changes
 * how events are named or numbered, old stored events would no longer match.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    static final Instant START = Instant.parse("2026-01-01T09:00:00Z");

    private GoldenScenarios() {
    }

    /** @return scenario name to a supplier of its JSON-able output, in a stable order */
    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> scenarios = new LinkedHashMap<>();
        scenarios.put("event_stream", GoldenScenarios::eventStream);
        scenarios.put("command_outcomes", GoldenScenarios::commandOutcomes);
        scenarios.put("optimistic_concurrency", GoldenScenarios::optimisticConcurrency);
        scenarios.put("replay_states", GoldenScenarios::replayStates);
        scenarios.put("snapshot_costs", GoldenScenarios::snapshotCosts);
        scenarios.putAll(AdvancedGoldenScenarios.all());
        return scenarios;
    }

    private static BankApplication app(int snapshotEvery) {
        return BankApplication.create(new ManualClock(START, Duration.ofSeconds(1)), snapshotEvery);
    }

    /** A small banking day: the full event log, the read model and the snapshots. */
    static Object eventStream() {
        BankApplication app = app(3);
        var c = app.commands();
        c.handle(new Command.OpenAccount("acc-ada", "Ada"));
        c.handle(new Command.OpenAccount("acc-bob", "Bob"));
        c.handle(new Command.Deposit("acc-ada", 10_000));
        c.handle(new Command.Deposit("acc-bob", 2_500));
        c.handle(new Command.Withdraw("acc-ada", 1_999));
        c.handle(new Command.Deposit("acc-ada", 1));
        c.handle(new Command.Withdraw("acc-bob", 2_500));
        c.handle(new Command.Deposit("acc-ada", 50));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("events", app.store().readAll(0).stream().map(BankHttpServer::eventJson).toList());
        out.put("readModel", app.projection().all().stream().map(BankHttpServer::summaryJson).toList());
        Map<String, Object> snapshots = new LinkedHashMap<>();
        for (String id : List.of("acc-ada", "acc-bob")) {
            app.snapshots().latest(id).ifPresent(s -> snapshots.put(id, Map.of(
                    "version", s.version(), "owner", s.owner(), "balanceCents", s.balanceCents())));
        }
        out.put("snapshots", snapshots);
        out.put("totals", Map.of(
                "depositedCents", app.projection().totalDepositedCents(),
                "withdrawnCents", app.projection().totalWithdrawnCents()));
        return out;
    }

    /** Accepted and rejected commands, in order, with the result of each. */
    static Object commandOutcomes() {
        BankApplication app = app(0);
        List<Command> script = List.of(
                new Command.Deposit("acc", 100),
                new Command.OpenAccount("acc", "Ada"),
                new Command.OpenAccount("acc", "Eve"),
                new Command.Deposit("acc", 0),
                new Command.Deposit("acc", 700),
                new Command.Withdraw("acc", 701),
                new Command.Withdraw("acc", 700),
                new Command.Withdraw("acc", 1),
                new Command.Deposit("acc", 5, 3L),
                new Command.Deposit("acc", 5, 4L));
        List<Map<String, Object>> results = new ArrayList<>();
        for (Command command : script) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("command", command.toString());
            try {
                row.put("result", "ok");
                row.put("version", app.commands().handle(command).newVersion());
            } catch (DomainException e) {
                row.put("result", e.reason().name());
            } catch (ConcurrencyException e) {
                row.put("result", "CONFLICT expected " + e.expectedVersion() + " actual " + e.actualVersion());
            }
            results.add(row);
        }
        return results;
    }

    /** Raw appends against the store with right and wrong expected versions. */
    static Object optimisticConcurrency() {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(START));
        long[][] attempts = {{0, 1}, {0, 1}, {1, 2}, {1, 1}, {3, 1}, {-1, 1}, {4, 1}};
        List<String> outcomes = new ArrayList<>();
        for (long[] attempt : attempts) {
            long expected = attempt[0];
            int count = (int) attempt[1];
            List<AccountEvent> events = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                events.add(store.currentVersion("s") == 0 && i == 0 && expected <= 0
                        ? new AccountOpened("s", "Ada") : new MoneyDeposited("s", 10));
            }
            try {
                List<StoredEvent> stored = store.append("s", expected, events);
                outcomes.add("expected " + expected + ": ok, now at " + stored.getLast().version());
            } catch (ConcurrencyException e) {
                outcomes.add("expected " + expected + ": conflict, actual " + e.actualVersion());
            }
        }
        return Map.of("outcomes", outcomes, "finalVersion", store.currentVersion("s"));
    }

    /** Balance after each version, computed by replaying prefixes of the stream. */
    static Object replayStates() {
        BankApplication app = app(0);
        app.commands().handle(new Command.OpenAccount("acc", "Ada"));
        long[] deposits = {1_000, 250, 4_000};
        for (long d : deposits) {
            app.commands().handle(new Command.Deposit("acc", d));
            app.commands().handle(new Command.Withdraw("acc", d / 2));
        }
        List<StoredEvent> stream = app.store().readStream("acc");
        List<Map<String, Object>> states = new ArrayList<>();
        for (int n = 1; n <= stream.size(); n++) {
            BankAccount state = BankAccount.replay("acc", stream.subList(0, n).stream().map(StoredEvent::event).toList());
            states.add(Map.of("version", state.version(), "balanceCents", state.balanceCents()));
        }
        return states;
    }

    /** Snapshot writes vs events replayed on load for several snapshot intervals. */
    static Object snapshotCosts() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int every : new int[] {0, 5, 10, 50}) {
            InMemoryEventStore store = new InMemoryEventStore(new ManualClock(START));
            SnapshotStore snapshots = new SnapshotStore();
            AccountRepository repo = new AccountRepository(store, snapshots, every);
            BankAccount account = repo.load("acc");
            repo.save(account, account.open("Ada"));
            for (int i = 0; i < 37; i++) {
                account = repo.load("acc");
                repo.save(account, account.deposit(1));
            }
            repo.load("acc");
            out.put("every_" + every, Map.of(
                    "events", store.size(),
                    "snapshotsSaved", snapshots.saves(),
                    "replayedOnLoad", repo.lastReplayedEvents()));
        }
        return out;
    }
}
