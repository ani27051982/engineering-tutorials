package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.RetryPolicy;
import com.tutorials.saga.core.Scheduler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The virtual clock, the back-off policy and the partition hashing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoreTest {

    @Test
    void schedulerRunsTasksInTimeOrderAndTiesInSchedulingOrder() {
        Scheduler s = new Scheduler();
        List<String> seen = new ArrayList<>();
        s.schedule(20, () -> seen.add("b"));
        s.schedule(10, () -> seen.add("a"));
        s.schedule(20, () -> seen.add("c"));
        Scheduler.Timer cancelled = s.schedule(15, () -> seen.add("never"));
        cancelled.cancel();
        s.runUntil(100);
        assertEquals(List.of("a", "b", "c"), seen);
        assertEquals(100, s.now());
        assertFalse(cancelled.pending());
    }

    @Test
    void tasksScheduledWhileRunningRunAtTheirOwnTime() {
        Scheduler s = new Scheduler();
        List<Long> at = new ArrayList<>();
        s.schedule(10, () -> s.schedule(5, () -> at.add(s.now())));
        s.runFor(Scheduler.ms(1));
        assertEquals(List.of(15L), at);
    }

    @Test
    void backoffDoublesUpToTheCapWithoutJitter() {
        RetryPolicy p = new RetryPolicy(100_000, 1_000_000, false);
        SplittableRandom rng = new SplittableRandom(1);
        assertEquals(100_000, p.backoff(1, rng));
        assertEquals(200_000, p.backoff(2, rng));
        assertEquals(400_000, p.backoff(3, rng));
        assertEquals(800_000, p.backoff(4, rng));
        assertEquals(1_000_000, p.backoff(5, rng));
        assertEquals(1_000_000, p.backoff(30, rng));
    }

    @Test
    void equalJitterStaysBetweenHalfAndAllOfTheBackoffAndSpreadsRetries() {
        RetryPolicy p = RetryPolicy.DEFAULT;
        SplittableRandom rng = new SplittableRandom(7);
        Map<Long, Integer> distinct = new HashMap<>();
        for (int i = 0; i < 1_000; i++) {
            long b = p.backoff(3, rng);
            assertTrue(b >= 200_000 && b <= 400_000, "backoff " + b);
            distinct.merge(b / 10_000, 1, Integer::sum);
        }
        assertTrue(distinct.size() > 15, "jitter should spread retries, got " + distinct.size() + " buckets");
    }

    @Test
    void partitionOfAnOrderIsStableAndCoversAllPartitions() {
        int[] count = new int[16];
        for (int i = 0; i < 16_000; i++) {
            int p = Hashing.partition("o-" + i, 16);
            assertEquals(p, Hashing.partition("o-" + i, 16));
            count[p]++;
        }
        for (int c : count) {
            assertTrue(c > 800 && c < 1_200, "partition got " + c);
        }
    }

    @Test
    void boundedLoadAssignmentNeverGivesAnInstanceMoreThanItsShare() {
        List<String> live = List.of("orch-1", "orch-2", "orch-3", "orch-4");
        for (int parts : new int[] {4, 16, 30, 32, 256}) {
            String[] a = Hashing.assign(parts, live);
            assertEquals(List.of(a), List.of(Hashing.assign(parts, live)));
            Map<String, Integer> per = new HashMap<>();
            for (String o : a) {
                per.merge(o, 1, Integer::sum);
            }
            int max = per.values().stream().mapToInt(x -> x).max().orElseThrow();
            int cap = (parts + live.size() - 1) / live.size();
            assertTrue(max <= cap, parts + " partitions, cap " + cap + ": " + per);
            assertEquals(live.size(), per.size(), "every instance gets partitions: " + per);
        }
    }

    @Test
    void plainRendezvousOnlyMovesTheLeaversPartitions() {
        List<String> four = List.of("orch-1", "orch-2", "orch-3", "orch-4");
        List<String> three = List.of("orch-1", "orch-3", "orch-4");
        for (int p = 0; p < 256; p++) {
            String before = Hashing.rendezvous(p, four);
            if (!before.equals("orch-2")) {
                assertEquals(before, Hashing.rendezvous(p, three));
            }
        }
    }

    @Test
    void runUntilStopsAtItsTimeEvenWhenACancelledTaskIsFirstInLine() {
        Scheduler s = new Scheduler();
        List<Long> at = new ArrayList<>();
        s.schedule(50, () -> at.add(-1L)).cancel();
        s.schedule(1_000_000, () -> at.add(s.now()));
        s.runUntil(100);
        assertEquals(List.of(), at, "a task due at 1,000,000 must not run before its time");
        assertEquals(100, s.now());
        s.runUntil(1_000_000);
        assertEquals(List.of(1_000_000L), at);
    }
}
