package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.PartitionMap;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The partitioned event store: routing by aggregate id, per-stream versions, one global
 * order with a publish watermark, and rebalancing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PartitionedEventStoreTest {

    private final PartitionedEventStore store = new PartitionedEventStore(new ManualClock(Instant.EPOCH), 4);

    /** Two stream ids that live in different partitions of a 4-partition store. */
    private static String[] twoPartitions() {
        PartitionMap map = PartitionMap.of(4);
        String first = "acc-0";
        for (int i = 1; ; i++) {
            if (map.partitionOf("acc-" + i) != map.partitionOf(first)) {
                return new String[] {first, "acc-" + i};
            }
        }
    }

    @Test
    void routesEveryStreamToOnePartitionAndKeepsPerStreamVersions() {
        store.append("a", EventStore.NO_STREAM, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 5)));
        store.append("b", EventStore.NO_STREAM, List.of(new AccountOpened("b", "Bob")));
        store.append("a", 2, List.of(new MoneyDeposited("a", 7)));
        assertEquals(3, store.currentVersion("a"));
        assertEquals(List.of(1L, 2L, 3L), store.readStream("a").stream().map(StoredEvent::version).toList());
        assertEquals(List.of(1L, 2L, 4L), store.readStream("a").stream().map(StoredEvent::globalPosition).toList());
        assertEquals(4, store.headPosition());
        assertEquals(store.partitionOf("a"), PartitionMap.of(4).partitionOf("a"), "same routing as the map");
        assertEquals(4, Arrays.stream(store.eventsPerPartition()).sum());
    }

    @Test
    void expectedVersionIsCheckedPerStream() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        ConcurrencyException e = assertThrows(ConcurrencyException.class,
                () -> store.append("a", 0, List.of(new MoneyDeposited("a", 1))));
        assertEquals(1, e.actualVersion());
        assertEquals(1, store.conflicts());
        assertEquals(1, store.headPosition(), "a rejected append reserves no position");
        assertThrows(IllegalArgumentException.class, () -> store.append("a", 1, List.of(new MoneyDeposited("b", 1))));
    }

    @Test
    void watermarkHidesPositionsAboveAnUnpublishedAppend() {
        String[] ids = twoPartitions();
        PartitionedEventStore.PendingPublish slow = store.beginAppend(ids[0], 0,
                List.of(new AccountOpened(ids[0], "Ada")));
        store.append(ids[1], 0, List.of(new AccountOpened(ids[1], "Bob")));
        assertEquals(2, store.reservedPosition());
        assertEquals(0, store.headPosition(), "position 1 is still in flight");
        assertTrue(store.readAll(0).isEmpty());
        assertEquals(1, store.readStream(ids[0]).size(), "its own stream already shows it");
        slow.publish();
        slow.publish(); // idempotent
        assertEquals(List.of(1L, 2L), store.readAll(0).stream().map(StoredEvent::globalPosition).toList());
        assertEquals(List.of(2L), store.readAll(1, 5).stream().map(StoredEvent::globalPosition).toList());
    }

    @Test
    void subscribersSeeGlobalOrderEvenWhenPartitionsPublishOutOfOrder() {
        String[] ids = twoPartitions();
        List<Long> seen = new ArrayList<>();
        store.subscribe(e -> seen.add(e.globalPosition()));
        PartitionedEventStore.PendingPublish slow = store.beginAppend(ids[0], 0,
                List.of(new AccountOpened(ids[0], "Ada")));
        store.append(ids[1], 0, List.of(new AccountOpened(ids[1], "Bob")));
        assertTrue(seen.isEmpty());
        slow.publish();
        assertEquals(List.of(1L, 2L), seen);
    }

    @Test
    void rebalanceMovesStreamsWithTheirHistoryAndKeepsPositions() {
        for (int i = 0; i < 200; i++) {
            String id = "acc-" + i;
            store.append(id, 0, List.of(new AccountOpened(id, "o"), new MoneyDeposited(id, i + 1)));
        }
        List<StoredEvent> before = store.readAll(0);
        PartitionedEventStore.Rebalance r = store.rebalance(5);
        assertEquals(5, store.partitionCount());
        assertEquals(200, r.streams());
        assertTrue(r.streamsMoved() > 0 && r.streamsMoved() < 80, "about a fifth moves: " + r.streamsMoved());
        assertEquals(2L * r.streamsMoved(), r.eventsMoved());
        assertEquals(before, store.readAll(0), "global positions are untouched");
        for (int i = 0; i < 200; i++) {
            assertEquals(2, store.currentVersion("acc-" + i));
        }
        store.append("acc-7", 2, List.of(new MoneyDeposited("acc-7", 1)));
        assertEquals(401, store.headPosition());
    }

    @Test
    void readAllIgnoringTheWatermarkSkipsHoles() {
        String[] ids = twoPartitions();
        store.beginAppend(ids[0], 0, List.of(new AccountOpened(ids[0], "Ada")));
        store.append(ids[1], 0, List.of(new AccountOpened(ids[1], "Bob")));
        assertEquals(List.of(2L),
                store.readAllIgnoringWatermark(0).stream().map(StoredEvent::globalPosition).toList());
        assertNotEquals(store.readAll(0), store.readAllIgnoringWatermark(0));
    }
}
