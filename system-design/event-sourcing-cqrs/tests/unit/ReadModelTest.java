package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.projection.ProjectionRebuild;
import com.tutorials.eventsourcing.projection.SwitchableReadModel;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
        assertSame(model.current(), model.current());
    }
}
