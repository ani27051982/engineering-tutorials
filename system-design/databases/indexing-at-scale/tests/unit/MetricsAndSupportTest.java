package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.metrics.LatencyHistogram;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.sim.DiskModel;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.support.Backoff;
import com.tutorials.indexing.support.Hashing;
import com.tutorials.indexing.support.VirtualClock;
import com.tutorials.indexing.support.Zipf;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The metrics registry (Prometheus text format), the buffer pool, the disk model and the small
 * support classes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndSupportTest {

    @Test
    void scrapeRendersCountersGaugesAndHistogramQuantiles() {
        Metrics m = new Metrics();
        m.counter("indexing_query_plans_total", "plans", "plan", "SeqScan").add(3);
        m.gauge("indexing_index_entries", "entries", () -> List.of(new Metrics.Sample(Map.of("index", "x"), 7)));
        LatencyHistogram h = m.histogram("indexing_http_request_latency_seconds", "latency", "route", "query");
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L);
        }
        String text = m.scrape();
        assertTrue(text.contains("# TYPE indexing_query_plans_total counter\n"), text);
        assertTrue(text.contains("indexing_query_plans_total{plan=\"SeqScan\"} 3\n"), text);
        assertTrue(text.contains("indexing_index_entries{index=\"x\"} 7\n"), text);
        assertTrue(text.contains("indexing_http_request_latency_seconds_count{route=\"query\"} 100\n"), text);
        assertTrue(text.contains("indexing_http_request_latency_quantile_seconds{route=\"query\",quantile=\"0.99\"}"),
                text);
    }

    @Test
    void histogramPercentilesAreNearTheTruth() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1_000; i++) {
            h.record(i);
        }
        assertEquals(1_000, h.count());
        assertTrue(Math.abs(h.percentileMicros(0.5) - 500) <= 10);
        assertTrue(Math.abs(h.percentileMicros(0.99) - 990) <= 10);
    }

    @Test
    void theBufferPoolEvictsTheLeastRecentlyUsedPageAndWritesBackDirtyOnes() {
        PageStore store = new PageStore(4096);
        BufferPool pool = new BufferPool(store, 8);
        long a = store.allocate("f", "a");
        long b = store.allocate("f", "b");
        long[] filler = new long[6];
        for (int i = 0; i < filler.length; i++) {
            filler[i] = store.allocate("f", "x" + i);
        }
        long c = store.allocate("f", "c");
        pool.read(b);
        pool.write(b); // b is dirty
        pool.read(a);
        for (long f : filler) {
            pool.read(f);
        }
        pool.read(a); // a is now the most recent; b is the least recent
        pool.read(c); // the pool is full: evicts b, which is dirty, so one write
        assertTrue(pool.contains(a) && pool.contains(c) && !pool.contains(b));
        assertEquals(1, pool.dirtyEvictions());
        assertEquals(9, pool.misses());
        assertEquals(2, pool.hits());
        assertEquals(1, store.writes());
        pool.write(c);
        assertEquals(1, pool.checkpoint());
        assertEquals(0, pool.dirtyPages());
    }

    @Test
    void theDiskModelQueuesReadsOnChannelsAndSerialisesCommits() {
        DiskModel d = new DiskModel(4, 1_000);
        assertEquals(DiskModel.READ_MICROS * 2, d.read(0, 2), "two dependent reads one after the other");
        long first = d.commit(0);
        long second = d.commit(0);
        assertEquals(DiskModel.WAL_SERIAL_MICROS + DiskModel.WAL_MICROS, first);
        assertEquals(first + DiskModel.WAL_SERIAL_MICROS, second, "the second commit waits for the log");
        d.background(5_000);
        assertEquals(4_000, d.stall(0), "an insert waits until the backlog is under the threshold");
        assertEquals(1, d.stalls());
    }

    @Test
    void backoffGrowsToItsCapWithEqualJitter() {
        Backoff b = new Backoff(5_000, 200_000);
        SplittableRandom r = new SplittableRandom(1);
        for (int attempt = 0; attempt < 12; attempt++) {
            long ceiling = Math.min(200_000, 5_000L << attempt);
            long d = b.delayMicros(attempt, r);
            assertTrue(d >= ceiling / 2 && d <= ceiling, attempt + ": " + d);
        }
    }

    @Test
    void zipfIsSkewedAndDeterministicForASeed() {
        Zipf z = new Zipf(1_000, 1.1);
        SplittableRandom a = new SplittableRandom(5);
        SplittableRandom b = new SplittableRandom(5);
        int top = 0;
        for (int i = 0; i < 10_000; i++) {
            int k = z.next(a);
            assertEquals(k, z.next(b));
            if (k <= 10) {
                top++;
            }
        }
        assertTrue(top > 4_000, "the 10 hottest of 1,000 keys get over 40% of draws: " + top);
    }

    @Test
    void hashBucketsAreEvenAndStable() {
        int[] counts = new int[16];
        for (long i = 0; i < 160_000; i++) {
            counts[Hashing.bucket(i, 16)]++;
        }
        for (int c : counts) {
            assertEquals(10_000, c, 400);
        }
        assertEquals(Hashing.bucket(42, 16), Hashing.bucket(42, 16));
    }

    @Test
    void virtualClockMovesOnlyWhenTold() {
        VirtualClock c = new VirtualClock();
        long t = c.nowMicros();
        assertEquals(t, c.nowMicros());
        c.advance(5_000);
        assertEquals(t + 5_000, c.nowMicros());
    }
}
