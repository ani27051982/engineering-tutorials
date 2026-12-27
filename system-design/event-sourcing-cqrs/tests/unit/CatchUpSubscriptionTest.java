package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.subscription.HandlerUnavailableException;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Catch-up subscriptions: batches, checkpoints, at-least-once redelivery after a restart,
 * idempotent projections and parked poison events.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatchUpSubscriptionTest {

    private final InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
    private final CheckpointStore checkpoints = new CheckpointStore();

    @BeforeEach
    void tenEvents() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        for (int i = 1; i <= 9; i++) {
            store.append("a", i, List.of(new MoneyDeposited("a", 10)));
        }
    }

    @Test
    void readsInBatchesAndCheckpointsEveryNEvents() {
        List<Long> seen = new ArrayList<>();
        CatchUpSubscription sub = new CatchUpSubscription("s", store, checkpoints, e -> seen.add(e.globalPosition()), 3, 1);
        assertEquals(4, sub.poll(4));
        assertEquals(3, checkpoints.load("s"), "saved after the third event");
        assertEquals(6, sub.lag());
        assertEquals(6, sub.catchUp(4, 100));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L), seen);
        assertEquals(9, checkpoints.load("s"));
        assertEquals(0, sub.poll(4), "caught up");
        sub.checkpointNow();
        assertEquals(10, checkpoints.load("s"));
    }

    @Test
    void aRestartRedeliversEverythingAfterTheSavedCheckpoint() {
        List<Long> seen = new ArrayList<>();
        new CatchUpSubscription("s", store, checkpoints, e -> seen.add(e.globalPosition()), 4, 1).poll(100);
        CatchUpSubscription restarted = new CatchUpSubscription("s", store, checkpoints,
                e -> seen.add(e.globalPosition()), 4, 1);
        assertEquals(8, restarted.position());
        assertEquals(2, restarted.poll(100));
        assertEquals(List.of(9L, 10L), seen.subList(10, 12), "9 and 10 were delivered twice");
    }

    @Test
    void projectionRowsIgnoreRedeliveredEventsAfterARestart() {
        AccountSummaryProjection projection = new AccountSummaryProjection(store);
        new CatchUpSubscription("s", store, checkpoints, projection, 4, 1).poll(100);
        assertEquals(90, projection.find("a").orElseThrow().balanceCents());
        projection.resumeFrom(checkpoints.load("s")); // the worker restarted, its rows survived
        new CatchUpSubscription("s", store, checkpoints, projection, 4, 1).poll(100);
        assertEquals(90, projection.find("a").orElseThrow().balanceCents());
        assertEquals(90, projection.totalDepositedCents());
        assertEquals(2, projection.skippedDuplicates());
        assertEquals(10, projection.lastPosition());
    }

    @Test
    void aPoisonEventIsRetriedThenParked() {
        List<Long> seen = new ArrayList<>();
        CatchUpSubscription sub = new CatchUpSubscription("p", store, checkpoints, e -> {
            if (e.globalPosition() == 5) {
                throw new IllegalStateException("bad event");
            }
            seen.add(e.globalPosition());
        }, 1, 2);
        assertEquals(4, sub.poll(100));
        assertEquals(4, sub.position(), "stopped before the failing event");
        assertEquals(6, sub.poll(100), "second failure parks it and moves on");
        assertEquals(List.of(5L), sub.parked().stream().map(StoredEvent::globalPosition).toList());
        assertEquals(List.of(1L, 2L, 3L, 4L, 6L, 7L, 8L, 9L, 10L), seen);
        assertEquals(10, checkpoints.load("p"));
    }

    @Test
    void checkpointsNeverMoveBackwards() {
        checkpoints.save("x", 7);
        checkpoints.save("x", 3);
        assertEquals(7, checkpoints.load("x"));
        assertEquals(0, checkpoints.load("unknown"));
        assertTrue(checkpoints.saves() >= 2);
        assertThrows(IllegalArgumentException.class,
                () -> new CatchUpSubscription("x", store, checkpoints, e -> { }, 0, 1));
    }

    @Test
    void anOutageOfTheReadModelParksNothing() {
        List<Long> seen = new ArrayList<>();
        boolean[] down = {true};
        CatchUpSubscription sub = new CatchUpSubscription("o", store, checkpoints, e -> {
            if (down[0]) {
                throw new HandlerUnavailableException("database down", null);
            }
            seen.add(e.globalPosition());
        }, 1, 3);
        for (int i = 0; i < 50; i++) {
            assertEquals(0, sub.poll(100), "waits at the first event");
        }
        down[0] = false;
        assertEquals(10, sub.poll(100));
        assertEquals(List.of(), sub.parked());
        assertEquals(10, seen.size());
    }
}
