package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.saga.TransferProcessManager;
import com.tutorials.eventsourcing.saga.TransferProcessManager.Transfer;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Looks for a way to make the transfer saga lose or create money: a thousand random
 * histories in which commands get lost, answers get lost, commands arrive late or out of
 * order, the manager dies at any store access or command, and sometimes its state is gone
 * and must come back from the event log.
 *
 * <p>Everything is seeded and runs on one thread and a manual clock: a failing seed fails
 * every time and names itself in the message.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TransferSagaSearchTest {

    private static final int HISTORIES = 1_000;
    private static final List<String> OPEN_ACCOUNTS = List.of("ada", "bob");
    private static final long EACH = 1_000;

    @Test
    void noHistoryOfCrashesLostAnswersAndLateCommandsLosesOrCreatesMoney() {
        for (long seed = 0; seed < HISTORIES; seed++) {
            new History(seed).run();
        }
    }

    /** The process dies here; an {@code Error} is caught by nobody but the test. */
    private static final class Killed extends Error {
        private static final long serialVersionUID = 1L;
    }

    private record Request(String id, String from, String to, long amountCents) {
    }

    private static final class History {
        final long seed;
        final SplittableRandom random;
        final BankApplication app = BankApplication.create(new ManualClock(Instant.EPOCH), 3);
        final ManualClock clock = new ManualClock(Instant.EPOCH);
        final List<Command> onTheWay = new ArrayList<>(); // sent, but not yet at the account
        boolean trouble = true;
        long deposited = EACH * OPEN_ACCOUNTS.size();
        final List<Request> requests = new ArrayList<>();
        Map<String, Transfer> state = durableState();
        CheckpointStore checkpoints = new CheckpointStore();
        TransferProcessManager manager;
        CatchUpSubscription subscription;

        History(long seed) {
            this.seed = seed;
            this.random = new SplittableRandom(seed);
            for (String id : OPEN_ACCOUNTS) {
                app.commands().handle(new Command.OpenAccount(id, id));
                app.commands().handle(new Command.Deposit(id, EACH));
            }
            restart();
        }

        boolean chance(double p) {
            return trouble && random.nextDouble() < p;
        }

        /** A table: a write can be the last thing the process does, or never happen. */
        Map<String, Transfer> durableState() {
            return new HashMap<>() {
                @Override
                public Transfer put(String id, Transfer t) {
                    if (chance(0.04)) {
                        throw new Killed();
                    }
                    Transfer old = super.put(id, t);
                    if (chance(0.02)) {
                        throw new Killed();
                    }
                    return old;
                }
            };
        }

        void restart() {
            if (chance(0.25)) { // the table is lost: back to an empty one and position 0
                state = durableState();
                checkpoints = new CheckpointStore();
            }
            manager = new TransferProcessManager(state, this::network, clock, 3, Duration.ofMillis(100));
            subscription = new CatchUpSubscription("transfers", app.store(), checkpoints, manager,
                    1 + random.nextInt(4), 3);
        }

        CommandResult network(Command command) {
            if (chance(0.03)) {
                throw new Killed();
            }
            if (chance(0.15)) {
                throw new IllegalStateException("lost on the way there");
            }
            if (chance(0.15)) {
                onTheWay.add(command);
                throw new IllegalStateException("no answer yet, it arrives later");
            }
            CommandResult result = app.commands().handle(command);
            if (chance(0.03)) {
                throw new Killed();
            }
            if (chance(0.2)) {
                throw new IllegalStateException("written, but the answer got lost");
            }
            return result;
        }

        void arriveLate() {
            if (!onTheWay.isEmpty()) {
                try {
                    app.commands().handle(onTheWay.remove(random.nextInt(onTheWay.size())));
                } catch (DomainException refused) {
                    // Nobody is waiting for this answer any more.
                }
            }
        }

        void step() {
            switch (random.nextInt(10)) {
                case 0, 1 -> {
                    Request r;
                    if (!requests.isEmpty() && random.nextInt(3) == 0) {
                        r = requests.get(random.nextInt(requests.size())); // a client asks again
                    } else {
                        String to = List.of("ada", "bob", "carl").get(random.nextInt(3)); // carl may not exist
                        r = new Request("t" + requests.size(), OPEN_ACCOUNTS.get(random.nextInt(2)), to,
                                1 + random.nextInt(700));
                        requests.add(r);
                    }
                    manager.start(r.id(), r.from(), r.to(), r.amountCents());
                }
                case 2, 3, 4 -> subscription.poll(1 + random.nextInt(5));
                case 5, 6 -> manager.tick();
                case 7 -> clock.advance(Duration.ofMillis(random.nextInt(400)));
                case 8 -> arriveLate();
                default -> {
                    if (random.nextInt(20) == 0 && !app.repository().load("carl").isOpen()) {
                        app.commands().handle(new Command.OpenAccount("carl", "Carl"));
                    }
                    app.commands().handle(new Command.Deposit("ada", 5));
                    deposited += 5;
                }
            }
        }

        void quietDown() {
            for (int i = 0; i < 12; i++) {
                subscription.catchUp(100, 100);
                clock.advance(Duration.ofMinutes(1));
                manager.tick();
            }
        }

        void run() {
            for (int i = 0; i < 80; i++) {
                try {
                    step();
                } catch (Killed dead) {
                    restart();
                }
                check(false);
            }
            trouble = false;
            restart();
            quietDown();
            check(true);
            while (!onTheWay.isEmpty()) { // the very last stragglers must not move anything twice
                arriveLate();
            }
            quietDown();
            check(true);
            assertTrue(state.values().stream().allMatch(t -> switch (t.status().name()) {
                case "COMPLETED", "COMPENSATED", "FAILED" -> true;
                default -> false;
            }), "seed " + seed + ": every transfer has ended: " + state);
        }

        /** The log is the judge: every debit has at most (at the end: exactly) one credit or refund. */
        void check(boolean finished) {
            Map<String, Long> debits = new HashMap<>();
            Set<String> settled = new HashSet<>();
            long moneyIn = 0;
            for (StoredEvent stored : app.store().readAll(0)) {
                switch (stored.event()) {
                    case MoneyDeposited e -> moneyIn += e.amountCents();
                    case TransferDebited e -> assertTrue(debits.put(e.transferId(), e.amountCents()) == null,
                            "seed " + seed + ": debited twice: " + e);
                    case TransferCredited e -> assertTrue(settled.add(e.transferId())
                            && debits.get(e.transferId()) == e.amountCents(), "seed " + seed + ": " + e);
                    case TransferRefunded e -> assertTrue(settled.add(e.transferId())
                            && debits.get(e.transferId()) == e.amountCents(), "seed " + seed + ": " + e);
                    default -> {
                        // moves no money
                    }
                }
            }
            long inFlight = debits.entrySet().stream().filter(d -> !settled.contains(d.getKey()))
                    .mapToLong(Map.Entry::getValue).sum();
            long balances = List.of("ada", "bob", "carl").stream()
                    .mapToLong(id -> app.repository().load(id).balanceCents()).sum();
            assertEquals(deposited, moneyIn);
            assertEquals(deposited, balances + inFlight, "seed " + seed + ": money lost or created");
            if (finished) {
                assertEquals(0, inFlight, "seed " + seed + ": money that belongs to nobody");
            }
        }
    }
}
