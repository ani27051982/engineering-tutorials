package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.projection.ProjectionRebuild;
import com.tutorials.eventsourcing.projection.SwitchableReadModel;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Read-your-writes waits, eventual consistency, and rebuilding a read model while it
 * serves.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ReadModelTest {

    private final InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));

    @Test
    void anUnsubscribedProjectionIsStaleUntilItCatchesUp() throws Exception {
        AccountSummaryProjection projection = new AccountSummaryProjection(store);
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        assertTrue(projection.find("a").isEmpty(), "eventual consistency: not there yet");
        assertEquals(1, projection.lag());
        assertFalse(projection.awaitPosition(1, Duration.ofMillis(20)), "times out instead of reading stale data");
        projection.catchUp();
        assertTrue(projection.awaitPosition(1, Duration.ZERO));
        assertEquals(0, projection.lag());
    }

    @Test
    void awaitPositionReturnsAsSoonAsAnotherThreadAppliesTheEvent() throws Exception {
        AccountSummaryProjection projection = new AccountSummaryProjection(store);
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 5)));
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                return;
            }
            projection.catchUp();
        });
        worker.start();
        assertTrue(projection.awaitPosition(2, Duration.ofSeconds(10)));
        assertEquals(5, projection.find("a").orElseThrow().balanceCents());
        worker.join();
    }

    @Test
    void rebuildReplaysInBatchesThenSwitchesWithoutDowntime() {
        AccountSummaryProjection old = new AccountSummaryProjection(store);
        SwitchableReadModel model = new SwitchableReadModel(old);
        store.subscribe(model);
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        for (int i = 1; i <= 100; i++) {
            store.append("a", i, List.of(new MoneyDeposited("a", 1)));
        }
        long[] servedDuringRebuild = {Long.MAX_VALUE};
        ProjectionRebuild.Result r = ProjectionRebuild.run(store, model, 20, 5, () -> {
            long v = store.currentVersion("a");
            store.append("a", v, List.of(new MoneyDeposited("a", 1)));
            servedDuringRebuild[0] = Math.min(servedDuringRebuild[0], model.find("a").orElseThrow().balanceCents());
        });
        assertTrue(servedDuringRebuild[0] >= 100, "the old read model served full answers during the replay");
        assertEquals(2, model.generation());
        assertEquals(store.headPosition(), model.lastPosition());
        assertEquals(store.currentVersion("a") - 1, model.find("a").orElseThrow().balanceCents());
        assertEquals(101, r.headAtStart());
        assertEquals(r.batches(), r.appendedDuringRebuild());
        store.append("a", store.currentVersion("a"), List.of(new MoneyDeposited("a", 1)));
        assertEquals(store.headPosition(), model.lastPosition(), "live events now reach the new projection");
        assertNotSame(old, model.current());
    }

    @Test
    void anEventDeliveredInTheMiddleOfASwitchIsNotLost() {
        AccountSummaryProjection old = new AccountSummaryProjection(store);
        SwitchableReadModel model = new SwitchableReadModel(old);
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 5)));
        store.readAll(0).forEach(model);
        List<StoredEvent> live = new ArrayList<>();
        // The new projection has just read the head when one more event is written and delivered.
        InMemoryEventStore history = store;
        AccountSummaryProjection fresh = new AccountSummaryProjection(new ReadOnlyStore(history) {
            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                List<StoredEvent> read = super.readAll(afterPosition);
                if (live.isEmpty()) {
                    live.addAll(history.append("a", 2, List.of(new MoneyDeposited("a", 7))));
                    model.accept(live.getFirst());
                }
                return read;
            }
        });
        model.switchTo(fresh);
        assertEquals(3, old.lastPosition());
        assertEquals(3, model.lastPosition(), "never older than what the old one already showed");
        assertEquals(12, model.find("a").orElseThrow().balanceCents());
    }

    /** Lets a test step in between the reads of a projection. */
    private abstract static class ReadOnlyStore implements EventStore {
        private final EventStore store;

        ReadOnlyStore(EventStore store) {
            this.store = store;
        }

        @Override
        public List<StoredEvent> append(String streamId, long expectedVersion, List<? extends AccountEvent> events) {
            throw new UnsupportedOperationException();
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
        public long currentVersion(String streamId) {
            return store.currentVersion(streamId);
        }

        @Override
        public void subscribe(Consumer<StoredEvent> listener) {
            throw new UnsupportedOperationException();
        }
    }
}
