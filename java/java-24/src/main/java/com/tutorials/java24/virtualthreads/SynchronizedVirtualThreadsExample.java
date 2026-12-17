package com.tutorials.java24.virtualthreads;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Synchronize virtual threads without pinning (JEP 491, Java 24, JVM change, no new API): a
 * virtual thread that blocks inside a {@code synchronized} block or method now unmounts from its
 * carrier (platform) thread, exactly like it does when blocking on a {@code ReentrantLock}.
 *
 * <p>The problem: in Java 21-23 a virtual thread that blocked while holding a monitor was
 * <em>pinned</em> to its carrier thread. With many such threads all carriers could be blocked,
 * so throughput collapsed or the application dead-locked; teams had to replace
 * {@code synchronized} with {@code ReentrantLock} everywhere (also in libraries). In Java 24 the
 * JVM tracks monitor ownership per virtual thread, so {@code synchronized} is fine again.
 *
 * <p>How it is shown: {@link Probe} starts 16 virtual threads that each sleep 200 ms inside their
 * own {@code synchronized} block, on a scheduler restricted to ONE carrier thread
 * ({@code -Djdk.virtualThreadScheduler.parallelism=1 -Djdk.virtualThreadScheduler.maxPoolSize=1}).
 * Pinned (Java 21-23), the sleeps run one after another: about 16 x 200 ms = 3.2 s. Unpinned
 * (Java 24+), they overlap: about 200 ms. The test launches the probe in a child JVM, because the
 * scheduler settings must be in place before the first virtual thread starts.
 *
 * @author Animesh Kumar Dubey
 */
public final class SynchronizedVirtualThreadsExample {

    /** Number of virtual threads the probe starts. */
    public static final int THREADS = 16;
    /** How long each thread sleeps while holding its monitor. */
    public static final int SLEEP_MILLIS = 200;

    private SynchronizedVirtualThreadsExample() {
    }

    /** A counter whose increment is synchronized, the classic shape that used to pin. */
    public static final class SynchronizedCounter {
        private long value;

        /** Adds one; holds the monitor briefly and yields while holding it. */
        public synchronized void increment() {
            long next = value + 1;
            Thread.yield(); // a virtual thread may unmount here even while holding the monitor
            value = next;
        }

        /**
         * Current value.
         *
         * @return the count
         */
        public synchronized long value() {
            return value;
        }
    }

    /**
     * Increments one synchronized counter from many virtual threads; mutual exclusion must still
     * hold after the change, so the total is exact.
     *
     * @param threads number of virtual threads
     * @param incrementsPerThread increments per thread
     * @return the final count
     */
    public static long countWithVirtualThreads(int threads, int incrementsPerThread) {
        SynchronizedCounter counter = new SynchronizedCounter();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < threads; t++) {
                executor.submit(() -> {
                    for (int i = 0; i < incrementsPerThread; i++) {
                        counter.increment();
                    }
                });
            }
        } // close() waits for all tasks
        return counter.value();
    }

    /**
     * Runs {@code threads} virtual threads that each sleep inside their own monitor and returns
     * the elapsed wall-clock time.
     *
     * @param threads number of threads
     * @param sleepMillis sleep per thread while holding the monitor
     * @return elapsed milliseconds
     * @throws Exception if a task fails
     */
    public static long sleepInsideMonitors(int threads, int sleepMillis) throws Exception {
        long start = System.nanoTime();
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < threads; t++) {
                Object monitor = new Object(); // one monitor per thread: no contention, only blocking
                futures.add(executor.submit(() -> {
                    synchronized (monitor) {
                        Thread.sleep(sleepMillis);
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** Entry point for the child JVM: prints "elapsedMillis=<n>". */
    public static final class Probe {

        private Probe() {
        }

        /**
         * Runs the timing experiment.
         *
         * @param args ignored
         * @throws Exception if a task fails
         */
        public static void main(String[] args) throws Exception {
            System.out.println("elapsedMillis=" + sleepInsideMonitors(THREADS, SLEEP_MILLIS));
        }
    }

    /**
     * Runs {@link Probe} in a child JVM with a single carrier thread.
     *
     * @return elapsed milliseconds reported by the child
     */
    public static long probeWithOneCarrier() {
        JavaLauncher.Result result = JavaLauncher.run(
                "-Djdk.virtualThreadScheduler.parallelism=1",
                "-Djdk.virtualThreadScheduler.maxPoolSize=1",
                "-cp", JavaLauncher.currentClassPath(),
                Probe.class.getName());
        if (result.exitCode() != 0) {
            throw new IllegalStateException("probe failed: " + result.allOutput());
        }
        return Long.parseLong(result.stdout().strip().substring("elapsedMillis=".length()));
    }

    /**
     * Prints the walkthrough. Timings vary, so only a verdict with a wide margin is printed.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Virtual threads blocking in synchronized no longer pin (JEP 491, Java 24) ==");
        out.println("10 virtual threads x 1000 synchronized increments = " + countWithVirtualThreads(10, 1000));
        long elapsed = probeWithOneCarrier();
        long serial = (long) THREADS * SLEEP_MILLIS;
        out.println(THREADS + " threads sleeping " + SLEEP_MILLIS + " ms inside synchronized, 1 carrier thread:");
        out.println("  pinned would take about " + serial + " ms; overlapped (not pinned): " + (elapsed < serial / 2));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
