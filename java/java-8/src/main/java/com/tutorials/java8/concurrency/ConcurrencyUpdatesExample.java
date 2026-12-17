package com.tutorials.java8.concurrency;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.StampedLock;

/**
 * Concurrency updates (JEP 155, Standard in Java 8), apart from CompletableFuture which has its
 * own package.
 *
 * <ul>
 *   <li>{@link LongAdder} / {@link LongAccumulator}: counters that stay fast under heavy
 *       contention. Instead of every thread fighting over one CAS'd variable (as with
 *       {@code AtomicLong}), each thread mostly updates its own cell and {@code sum()} adds the
 *       cells. Use for statistics; use {@code AtomicLong} when you need compare-and-set.</li>
 *   <li>{@link StampedLock}: a read/write lock with an <em>optimistic read</em> mode. A reader
 *       takes a stamp without locking, reads, then validates the stamp; only if a writer
 *       intervened does it fall back to a real read lock. Not reentrant.</li>
 *   <li>{@link ConcurrentHashMap} gained lambda methods ({@code compute}, {@code merge},
 *       bulk {@code forEach}/{@code reduce}/{@code search} with a parallelism threshold),
 *       {@code mappingCount()} and {@code newKeySet()} for a concurrent Set.</li>
 *   <li>Atomic classes gained {@code updateAndGet}/{@code accumulateAndGet} with a lambda.</li>
 *   <li>{@code ThreadLocal.withInitial(supplier)} replaces subclassing ThreadLocal.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ConcurrencyUpdatesExample {

    private ConcurrencyUpdatesExample() {
    }

    /**
     * Increments a LongAdder from several threads.
     *
     * @param threads number of threads
     * @param perThread increments per thread
     * @return the final sum (always threads * perThread)
     * @throws InterruptedException if interrupted while waiting
     */
    public static long countWithLongAdder(int threads, int perThread) throws InterruptedException {
        LongAdder adder = new LongAdder();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int t = 0; t < threads; t++) {
            pool.execute(() -> {
                for (int i = 0; i < perThread; i++) {
                    adder.increment();
                }
            });
        }
        pool.shutdown();
        if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("workers did not finish");
        }
        return adder.sum();
    }

    /**
     * LongAccumulator generalises LongAdder to any associative function, here max.
     *
     * @param values the values to fold in
     * @return the maximum seen
     */
    public static long maxWithAccumulator(long... values) {
        // identity Long.MIN_VALUE: the neutral element for max.
        LongAccumulator max = new LongAccumulator(Long::max, Long.MIN_VALUE);
        for (long v : values) {
            max.accumulate(v);
        }
        return max.get();
    }

    /** A 2D point guarded by a StampedLock, the example from the StampedLock Javadoc. */
    public static final class Point {
        private final StampedLock lock = new StampedLock();
        private double x;
        private double y;

        /**
         * Moves the point under the write lock.
         *
         * @param dx delta x
         * @param dy delta y
         */
        public void move(double dx, double dy) {
            long stamp = lock.writeLock();
            try {
                x += dx;
                y += dy;
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        /**
         * Reads with an optimistic stamp first; falls back to a read lock if a write happened.
         *
         * @return distance from the origin
         */
        public double distanceFromOrigin() {
            long stamp = lock.tryOptimisticRead(); // no locking at all, just a version number
            double curX = x;
            double curY = y;
            if (!lock.validate(stamp)) {          // a writer got in between: read again properly
                stamp = lock.readLock();
                try {
                    curX = x;
                    curY = y;
                } finally {
                    lock.unlockRead(stamp);
                }
            }
            return Math.sqrt(curX * curX + curY * curY);
        }

        /**
         * Shows that an optimistic stamp is invalidated by a write.
         *
         * @return whether the stamp was valid before and after a write
         */
        public String stampValidity() {
            long stamp = lock.tryOptimisticRead();
            boolean before = lock.validate(stamp);
            move(1, 1);
            boolean after = lock.validate(stamp);
            return "valid before write=" + before + ", after write=" + after;
        }
    }

    /**
     * ConcurrentHashMap merge from many threads, then a parallel bulk reduce.
     *
     * @param words words to count (each counted by a separate task)
     * @return "word=count" entries, sorted, followed by the total from reduceValues
     * @throws InterruptedException if interrupted while waiting
     */
    public static List<String> concurrentWordCount(List<String> words) throws InterruptedException {
        ConcurrentHashMap<String, Long> counts = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (String w : words) {
            pool.execute(() -> counts.merge(w, 1L, Long::sum)); // atomic per key
        }
        pool.shutdown();
        if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("workers did not finish");
        }
        List<String> out = new ArrayList<>();
        for (String key : new TreeSet<>(counts.keySet())) {
            out.add(key + "=" + counts.get(key));
        }
        // Bulk operation: parallelismThreshold 1 = may use the common pool for any size.
        Long total = counts.reduceValues(1, Long::sum);
        out.add("total=" + total + ", mappingCount=" + counts.mappingCount());
        return out;
    }

    /**
     * ConcurrentHashMap.newKeySet gives a thread-safe Set (there is no ConcurrentHashSet class).
     *
     * @param items items, possibly with duplicates
     * @return the distinct items, sorted
     */
    public static Set<String> concurrentSet(List<String> items) {
        Set<String> set = ConcurrentHashMap.newKeySet();
        items.parallelStream().forEach(set::add); // safe: the set is concurrent
        return new TreeSet<>(set);
    }

    /**
     * updateAndGet / accumulateAndGet on AtomicInteger.
     *
     * @return the values after each update
     */
    public static String atomicLambdas() {
        AtomicInteger a = new AtomicInteger(5);
        int doubled = a.updateAndGet(x -> x * 2);             // 10
        int plus7 = a.accumulateAndGet(7, Integer::sum);       // 17
        int capped = a.updateAndGet(x -> Math.min(x, 12));     // 12
        return "updateAndGet(x*2)=" + doubled + ", accumulateAndGet(7,+)=" + plus7 + ", cap at 12=" + capped;
    }

    /**
     * ThreadLocal.withInitial: each thread gets its own StringBuilder.
     *
     * @return what the current thread's buffer contains after two appends
     */
    public static String threadLocalWithInitial() {
        ThreadLocal<StringBuilder> buffer = ThreadLocal.withInitial(StringBuilder::new);
        buffer.get().append("per-");
        buffer.get().append("thread");
        String value = buffer.get().toString();
        buffer.remove(); // always clean up thread-locals on pooled threads
        return value;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Concurrency updates (JEP 155, Standard in Java 8) ==");
        try {
            out.println("LongAdder 4 threads x 10000 = " + countWithLongAdder(4, 10_000));
            out.println("LongAccumulator max(3, 42, 7) = " + maxWithAccumulator(3, 42, 7));
            Point p = new Point();
            p.move(3, 4);
            out.println("StampedLock optimistic read distance = " + p.distanceFromOrigin());
            out.println("StampedLock " + new Point().stampValidity());
            for (String line : concurrentWordCount(java.util.Arrays.asList("a", "b", "a", "c", "a", "b"))) {
                out.println("CHM merge: " + line);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("interrupted");
        }
        out.println("newKeySet: " + concurrentSet(java.util.Arrays.asList("x", "y", "x", "z", "y")));
        out.println(atomicLambdas());
        out.println("ThreadLocal.withInitial: " + threadLocalWithInitial());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
