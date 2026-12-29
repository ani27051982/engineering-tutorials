package com.tutorials.java20.preview.virtualthreads;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * JEP 436 (PREVIEW in Java 20, second preview): virtual threads.
 *
 * <p>Virtual threads are {@link Thread}s that the JDK schedules on a small pool of carrier OS
 * threads. A virtual thread that blocks on I/O, {@code sleep} or a {@code java.util.concurrent}
 * lock is unmounted and its carrier runs other work, so blocking code scales to hundreds of
 * thousands of concurrent tasks. The API is the same as in Java 19 (first preview):
 * {@code Thread.ofVirtual()}, {@code Thread.startVirtualThread}, {@code Thread.isVirtual()},
 * {@code Executors.newVirtualThreadPerTaskExecutor()} and
 * {@code Executors.newThreadPerTaskExecutor(factory)}. The second preview changed no
 * API; it gave the feature more time for feedback. The small APIs that came with the first preview
 * ({@code Thread.join(Duration)}, {@code Thread.sleep(Duration)}, {@code Thread.threadId()},
 * {@code Future.resultNow()}, {@code ExecutorService.close()}...) are already final since Java
 * 19, and JFR events and thread dumps cover virtual threads. Final in Java 21 (JEP 444).
 *
 * <p>Good habits shown here: one virtual thread per task (never pool them), structured
 * clean-up with try-with-resources on the executor, and {@link ReentrantLock} instead of
 * {@code synchronized} around blocking calls, because blocking while holding a monitor pins
 * the virtual thread to its carrier in this release.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualThreads {

    private VirtualThreads() {
    }

    /** Facts a virtual thread reports about itself. */
    public static String describeVirtualThread() throws InterruptedException {
        StringBuilder seen = new StringBuilder();
        Thread thread = Thread.ofVirtual().name("vt-lesson").unstarted(() -> {
            Thread me = Thread.currentThread();
            seen.append(me.getName()).append(" virtual=").append(me.isVirtual())
                    .append(" daemon=").append(me.isDaemon());
        });
        thread.start();
        thread.join();
        return seen.toString();
    }

    /**
     * Simulates {@code requests} calls to a slow back end (each blocks for {@code latency}),
     * one virtual thread per call, and returns how many completed.
     */
    public static int fanOut(int requests, Duration latency) throws Exception {
        List<Future<Integer>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                int request = i;
                results.add(executor.submit(() -> {
                    Thread.sleep(latency); // unmounts: the carrier is free meanwhile
                    return request;
                }));
            }
        } // close() waits for every task
        int completed = 0;
        for (Future<Integer> result : results) {
            if (result.state() == Future.State.SUCCESS) {
                completed++;
            }
        }
        return completed;
    }

    /**
     * {@code newThreadPerTaskExecutor(factory)}: one new thread per task from any factory; with
     * a named virtual-thread factory the names are predictable. Returns the sorted names.
     */
    public static List<String> namedWorkers(int count) throws Exception {
        ThreadFactory factory = Thread.ofVirtual().name("crawler-", 0).factory();
        List<Future<String>> names = new ArrayList<>();
        try (ExecutorService executor = Executors.newThreadPerTaskExecutor(factory)) {
            for (int i = 0; i < count; i++) {
                names.add(executor.submit(() -> Thread.currentThread().getName()));
            }
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (Future<String> name : names) {
            sorted.add(name.resultNow());
        }
        return new ArrayList<>(sorted);
    }

    /**
     * Many virtual threads updating shared state under a {@link ReentrantLock} (which does not
     * pin the carrier, unlike {@code synchronized} in Java 20). Returns the final counter.
     */
    public static int lockedCounter(int threads, int incrementsEach) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        int[] counter = new int[1];
        List<Thread> started = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            started.add(Thread.startVirtualThread(() -> {
                for (int i = 0; i < incrementsEach; i++) {
                    lock.lock();
                    try {
                        counter[0]++;
                    } finally {
                        lock.unlock();
                    }
                }
            }));
        }
        for (Thread thread : started) {
            thread.join();
        }
        return counter[0];
    }

    /** Counts how many of the tasks ran on virtual threads (all of them). */
    public static int tasksOnVirtualThreads(int tasks) throws InterruptedException {
        AtomicInteger virtual = new AtomicInteger();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < tasks; i++) {
                executor.execute(() -> {
                    if (Thread.currentThread().isVirtual()) {
                        virtual.incrementAndGet();
                    }
                });
            }
        }
        return virtual.get();
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 20, JEP 436 (2nd preview)] virtual threads");
        try {
            out.println(describeVirtualThread());
            out.println("fanOut(10000 requests x 100 ms) completed = " + fanOut(10_000, Duration.ofMillis(100)));
            out.println("newThreadPerTaskExecutor names = " + namedWorkers(3));
            out.println("ReentrantLock counter, 100 threads x 1000 = " + lockedCounter(100, 1000));
            out.println("tasks that ran on virtual threads = " + tasksOnVirtualThreads(50) + " of 50");
            out.println("main thread is virtual = " + Thread.currentThread().isVirtual());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
