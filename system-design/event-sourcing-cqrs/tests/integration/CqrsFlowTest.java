package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * All five examples together, in-process: command handler -> repository with
 * snapshots -> event store with optimistic concurrency -> projection.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CqrsFlowTest {

    private final BankApplication app = BankApplication.create(
            new ManualClock(Instant.parse("2026-06-01T00:00:00Z"), Duration.ofMillis(10)), 4);
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    @AfterEach
    void shutdown() {
        pool.shutdownNow();
    }

    private List<Future<?>> runConcurrently(int tasks, Runnable task) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                task.run();
                return null;
            }));
        }
        start.countDown(); // release every thread at once to maximise contention
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        return futures;
    }

    @Test
    void readModelFollowsTheWriteModel() {
        app.commands().handle(new Command.OpenAccount("acc-1", "Ada"));
        app.commands().handle(new Command.OpenAccount("acc-2", "Bob"));
        app.commands().handle(new Command.Deposit("acc-1", 10_000));
        app.commands().handle(new Command.Deposit("acc-2", 2_500));
        app.commands().handle(new Command.Withdraw("acc-1", 3_000));

        AccountSummary ada = app.projection().find("acc-1").orElseThrow();
        assertEquals(7_000, ada.balanceCents());
        assertEquals(2, ada.transactionCount());
        assertEquals(app.repository().load("acc-1").balanceCents(), ada.balanceCents());
        assertEquals(List.of("acc-1", "acc-2"),
                app.projection().topByBalance(2).stream().map(AccountSummary::accountId).toList());
    }

    @Test
    void concurrentDepositsAreAllAppliedExactlyOnce() throws Exception {
        app.commands().handle(new Command.OpenAccount("hot", "Ada"));
        // The handler retries up to 5 times; with 8 threads on one stream a
        // command can still lose 5 races in a row, so the caller tries again,
        // as a real client would after a 409.
        runConcurrently(200, () -> {
            while (true) {
                try {
                    app.commands().handle(new Command.Deposit("hot", 100));
                    return;
                } catch (ConcurrencyException e) {
                    // nothing was written; safe to resend
                }
            }
        });

        BankAccount account = app.repository().load("hot");
        assertEquals(20_000, account.balanceCents());
        assertEquals(201, account.version());
        List<Long> versions = app.store().readStream("hot").stream().map(StoredEvent::version).toList();
        for (int i = 0; i < versions.size(); i++) {
            assertEquals(i + 1, versions.get(i)); // no gaps, no duplicates
        }
        assertEquals(20_000, app.projection().find("hot").orElseThrow().balanceCents());
        // Snapshots every 4 events: the last load replayed fewer than 4 events.
        assertTrue(app.repository().lastReplayedEvents() < 4);
        assertEquals(200, app.snapshots().latest("hot").orElseThrow().version());
    }

    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        app.commands().handle(new Command.OpenAccount("acc", "Ada"));
        app.commands().handle(new Command.Deposit("acc", 1_000));
        AtomicInteger rejected = new AtomicInteger();
        runConcurrently(25, () -> {
            while (true) {
                try {
                    app.commands().handle(new Command.Withdraw("acc", 100));
                    return;
                } catch (DomainException e) {
                    rejected.incrementAndGet(); // insufficient funds: a final answer
                    return;
                } catch (ConcurrencyException e) {
                    // gave up after retries; try again
                }
            }
        });
        assertEquals(0, app.repository().load("acc").balanceCents());
        assertEquals(15, rejected.get());
        assertEquals(0, app.projection().find("acc").orElseThrow().balanceCents());
    }

    @Test
    void aNewProjectionBuiltLaterFromHistoryMatchesTheLiveOne() {
        for (int i = 0; i < 5; i++) {
            app.commands().handle(new Command.OpenAccount("acc-" + i, "Owner " + i));
            app.commands().handle(new Command.Deposit("acc-" + i, 1_000L * (i + 1)));
        }
        app.commands().handle(new Command.Withdraw("acc-3", 500));
        var late = new AccountSummaryProjection(app.store());
        late.catchUp();
        assertEquals(app.projection().all(), late.all());
        assertEquals(app.projection().totalDepositedCents(), late.totalDepositedCents());
    }

    @Test
    void snapshotAndFullReplayAgree() {
        app.commands().handle(new Command.OpenAccount("s", "Ada"));
        for (int i = 1; i <= 13; i++) {
            app.commands().handle(new Command.Deposit("s", i));
        }
        BankAccount viaSnapshot = app.repository().load("s");
        BankAccount viaReplay = BankAccount.replay("s",
                app.store().readStream("s").stream().map(StoredEvent::event).toList());
        assertEquals(viaReplay.balanceCents(), viaSnapshot.balanceCents());
        assertEquals(viaReplay.version(), viaSnapshot.version());
        assertEquals(2, app.repository().lastReplayedEvents()); // snapshot at 12, events 13 and 14
    }

    @Test
    void rebuildingTheProjectionWhileCommandsRunNeitherHangsNorLosesEvents() throws Exception {
        app.commands().handle(new Command.OpenAccount("busy", "Ada"));
        Future<?> writer = pool.submit(() -> {
            for (int i = 0; i < 2_000; i++) {
                app.commands().handle(new Command.Deposit("busy", 1));
            }
        });
        Future<Integer> rebuilder = pool.submit(() -> {
            int rebuilds = 0;
            while (!writer.isDone() || rebuilds == 0) {
                app.projection().rebuild();
                rebuilds++;
            }
            return rebuilds;
        });
        writer.get(60, TimeUnit.SECONDS);
        assertTrue(rebuilder.get(60, TimeUnit.SECONDS) > 0);
        assertEquals(2_000, app.projection().find("busy").orElseThrow().balanceCents());
        assertEquals(2_001, app.projection().lastPosition());
    }
}
