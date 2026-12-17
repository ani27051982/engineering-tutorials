package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Many threads appending to many streams across partitions at once: the global
 * position stays gap-free, each stream's versions stay contiguous, and a live
 * subscriber and a polling reader see every position exactly once, in order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConcurrentPartitionedStoreTest {

    @Test
    void positionsAreContiguousAndSeenOnceInOrderUnderConcurrency() throws Exception {
        PartitionedEventStore store = new PartitionedEventStore(new ManualClock(Instant.EPOCH), 8);
        List<Long> delivered = new ArrayList<>();
        store.subscribe(e -> delivered.add(e.globalPosition())); // called under the sequencer lock
        int threads = 4;
        int streams = 40;
        int perThread = 1_000;
        for (int s = 0; s < streams; s++) {
            store.append("s" + s, 0, List.of(new AccountOpened("s" + s, "x")));
        }
        AtomicLong conflicts = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
        List<Future<?>> writers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int seed = t;
            writers.add(pool.submit(() -> {
                for (int i = 0; i < perThread; i++) {
                    String id = "s" + ((seed * 7 + i) % streams);
                    while (true) {
                        try {
                            store.append(id, store.currentVersion(id), List.of(new MoneyDeposited(id, 1)));
                            break;
                        } catch (ConcurrencyException e) {
                            conflicts.incrementAndGet();
                        }
                    }
                }
            }));
        }
        long total = streams + (long) threads * perThread;
        Future<List<Long>> reader = pool.submit(() -> {
            List<Long> seen = new ArrayList<>();
            long after = 0;
            while (after < total) {
                for (StoredEvent e : store.readAll(after, 500)) {
                    seen.add(e.globalPosition());
                    after = e.globalPosition();
                }
            }
            return seen;
        });
        for (Future<?> w : writers) {
            w.get(60, TimeUnit.SECONDS);
        }
        List<Long> polled = reader.get(60, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(total, store.headPosition());
        for (int i = 0; i < total; i++) {
            assertEquals(i + 1L, polled.get(i), "the polling reader skipped or repeated a position");
            assertEquals(i + 1L, delivered.get(i), "the live subscriber skipped or repeated a position");
        }
        long sum = 0;
        for (int s = 0; s < streams; s++) {
            List<StoredEvent> events = store.readStream("s" + s);
            for (int v = 0; v < events.size(); v++) {
                assertEquals(v + 1L, events.get(v).version());
            }
            sum += events.size();
        }
        assertEquals(total, sum);
        assertEquals(conflicts.get(), store.conflicts());
        assertTrue(store.subscriberFailures() == 0);
    }
}
