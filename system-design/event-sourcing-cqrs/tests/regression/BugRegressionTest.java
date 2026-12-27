package regression;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions: each test guards against one bug that is easy to
 * reintroduce.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static BankApplication app(int snapshotEvery) {
        return BankApplication.create(new ManualClock(Instant.EPOCH), snapshotEvery);
    }

    /** Bug: the overdraft check used {@code >=}, so emptying an account was refused. */
    @Test
    void withdrawingExactBalanceIsAllowed() {
        BankApplication app = app(0);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        app.commands().handle(new Command.Deposit("a", 500));
        assertDoesNotThrow(() -> app.commands().handle(new Command.Withdraw("a", 500)));
        assertEquals(0, app.repository().load("a").balanceCents());
    }

    /**
     * Bug: snapshots were taken only when {@code version % N == 0}. An append of
     * several events can jump from version 4 to 6 with N = 5 and the snapshot was
     * silently skipped, so replays grew without bound.
     */
    @Test
    void snapshotIsTakenWhenABatchJumpsOverAMultipleOfN() {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
        SnapshotStore snapshots = new SnapshotStore();
        AccountRepository repo = new AccountRepository(store, snapshots, 5);
        BankAccount account = repo.load("a");
        repo.save(account, account.open("Ada"));
        for (int i = 0; i < 3; i++) {
            account = repo.load("a");
            repo.save(account, account.deposit(1)); // versions 2, 3, 4
        }
        account = repo.load("a");
        List<AccountEvent> batch = List.of(new MoneyDeposited("a", 1), new MoneyDeposited("a", 1));
        repo.save(account, batch); // 4 -> 6, jumping over 5
        assertEquals(6, snapshots.latest("a").orElseThrow().version());
    }

    /**
     * Bug: loading after a snapshot re-read the stream from {@code snapshot.version() - 1}
     * (or from 0), applying some events twice and inflating the balance.
     */
    @Test
    void eventsAfterSnapshotAreAppliedExactlyOnce() {
        BankApplication app = app(2);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        for (int i = 0; i < 5; i++) {
            app.commands().handle(new Command.Deposit("a", 100));
        }
        BankAccount loaded = app.repository().load("a");
        assertEquals(500, loaded.balanceCents());
        assertEquals(6, loaded.version());
        assertEquals(0, app.repository().lastReplayedEvents()); // snapshot is exactly at version 6
    }

    /**
     * Bug: version check and append were two separate steps without a lock, so
     * two writers with the same expected version could both succeed (lost update).
     */
    @Test
    void concurrentAppendsWithSameExpectedVersionOnlyOneWins() throws Exception {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
        store.append("s", 0, List.of(new AccountOpened("s", "Ada")));
        int writers = 16;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    store.append("s", 1, List.of(new MoneyDeposited("s", 1)));
                    return true;
                } catch (ConcurrencyException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int winners = 0;
        for (Future<Boolean> r : results) {
            winners += r.get(10, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdownNow();
        assertEquals(1, winners);
        assertEquals(2, store.currentVersion("s"));
    }

    /** Bug: a redelivered event (at-least-once delivery) was counted twice in the read model. */
    @Test
    void projectionIgnoresRedeliveredEvents() {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
        AccountSummaryProjection projection = new AccountSummaryProjection(store);
        store.subscribe(projection);
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 300)));
        StoredEvent deposit = store.readStream("a").get(1);
        projection.accept(deposit);
        projection.accept(deposit);
        assertEquals(300, projection.find("a").orElseThrow().balanceCents());
        assertEquals(300, projection.totalDepositedCents());
    }

    /**
     * Bug: a failed append left half of a multi-event batch in the stream (the
     * events were added one by one and the check failed midway).
     */
    @Test
    void rejectedAppendWritesNothing() {
        InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        assertThrows(IllegalArgumentException.class, () -> store.append("a", 1,
                List.of(new MoneyDeposited("a", 1), new MoneyDeposited("other", 1))));
        assertEquals(1, store.currentVersion("a"));
        assertEquals(1, store.size());
    }

    /**
     * Bug: two concurrent OpenAccount commands for the same id surfaced the loser
     * as a generic version conflict (HTTP 409 with a confusing message) or, worse,
     * retried and appended a second AccountOpened.
     */
    @Test
    void racingOpensYieldExactlyOneAccountOpened() throws Exception {
        BankApplication app = app(0);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String owner = "owner-" + i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    app.commands().handle(new Command.OpenAccount("dup", owner));
                    return "ok";
                } catch (DomainException e) {
                    return e.reason().name();
                }
            }));
        }
        start.countDown();
        int ok = 0;
        for (Future<String> r : results) {
            String outcome = r.get(10, TimeUnit.SECONDS);
            assertTrue(outcome.equals("ok") || outcome.equals("ALREADY_EXISTS"), outcome);
            ok += outcome.equals("ok") ? 1 : 0;
        }
        pool.shutdownNow();
        assertEquals(1, ok);
        assertEquals(1, app.store().currentVersion("dup"));
    }

    /**
     * Bug: the balance is a {@code long} and nobody checked that a deposit still fits, so two
     * huge deposits wrapped it around to -2, for ever, because events are never edited.
     */
    @Test
    void bugTwoHugeDepositsWrappedToANegativeBalance() {
        BankApplication app = app(0);
        app.commands().handle(new Command.OpenAccount("a", "Ada"));
        app.commands().handle(new Command.Deposit("a", Long.MAX_VALUE));
        assertThrows(DomainException.class, () -> app.commands().handle(new Command.Deposit("a", Long.MAX_VALUE)));
        assertEquals(Long.MAX_VALUE, app.repository().load("a").balanceCents());
    }
}
