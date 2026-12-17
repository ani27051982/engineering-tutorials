package com.tutorials.java19.preview.virtualthreads;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * JEP 425 (PREVIEW in Java 19, first preview): virtual threads.
 *
 * <p>A platform thread is a thin wrapper around an OS thread: about a megabyte of stack, an
 * expensive context switch, a few thousand per machine at most. A server that handles each
 * request on its own thread ("thread-per-request", the simplest model to write and debug) runs
 * out of threads long before it runs out of CPU, because most requests are just waiting on I/O.
 * The workaround was asynchronous, callback-style code that is hard to read and debug.
 *
 * <p>A <b>virtual thread</b> is a {@link Thread} implemented by the JDK, not the OS. When it
 * blocks (sleep, socket read, lock wait...) the JDK unmounts it from its carrier OS thread,
 * which immediately runs another virtual thread. Millions can exist at once, so plain blocking
 * code scales like asynchronous code. API added in Java 19 (all preview):
 * <ul>
 *   <li>{@link Thread#ofVirtual()} / {@link Thread#ofPlatform()} builders, with
 *       {@code name(prefix, start)}, {@code start}, {@code unstarted} and {@code factory()};</li>
 *   <li>{@link Thread#startVirtualThread(Runnable)} and {@link Thread#isVirtual()};</li>
 *   <li>{@link Executors#newVirtualThreadPerTaskExecutor()}: a new virtual thread per task, no
 *       pool (pooling cheap threads is pointless).</li>
 * </ul>
 * Rules worth knowing: virtual threads are always daemon threads with normal priority; they are
 * not listed by {@code Thread.getAllStackTraces()}; a virtual thread blocked inside a
 * {@code synchronized} block or a native call "pins" its carrier (prefer
 * {@code ReentrantLock} around blocking I/O). Preview: compile and run with
 * {@code --enable-preview} on JDK 19.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualThreads {

    private VirtualThreads() {
    }

    /** Starts one named virtual thread, waits for it and reports what it saw about itself. */
    public static String describeVirtualThread() throws InterruptedException {
        StringBuilder seen = new StringBuilder();
        Thread thread = Thread.ofVirtual().name("lesson-vt").start(() -> {
            Thread me = Thread.currentThread();
            seen.append(me.getName()).append(" virtual=").append(me.isVirtual())
                    .append(" daemon=").append(me.isDaemon())
                    .append(" priority=").append(me.getPriority());
        });
        thread.join();
        return seen.toString();
    }

    /** Names produced by a virtual-thread factory with a counter: prefix + start, start+1, ... */
    public static List<String> factoryNames(int count) {
        ThreadFactory factory = Thread.ofVirtual().name("worker-", 1).factory();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            names.add(factory.newThread(() -> { }).getName());
        }
        return names;
    }

    /**
     * Runs {@code tasks} tasks that each block for {@code blockFor}, one virtual thread per task.
     * With 10,000 tasks of 100 ms this takes a fraction of a second; a pool of 200 platform
     * threads would need about 5 seconds.
     *
     * @return number of tasks that completed
     */
    public static int runBlockingTasks(int tasks, Duration blockFor) throws Exception {
        AtomicInteger done = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>(tasks);
        // try-with-resources: close() waits for every task (ExecutorService.close is new in 19).
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            IntStream.range(0, tasks).forEach(i -> futures.add(executor.submit(() -> {
                Thread.sleep(blockFor); // blocking is fine: the carrier thread is released
                done.incrementAndGet();
                return i;
            })));
        }
        for (Future<?> f : futures) {
            f.get(); // all finished already; rethrows if any task failed
        }
        return done.get();
    }

    /** Virtual threads cannot be made non-daemon: setDaemon(false) is rejected. */
    public static String setDaemonFalse() {
        Thread thread = Thread.ofVirtual().unstarted(() -> { });
        try {
            thread.setDaemon(false);
            return "accepted";
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        }
    }

    /** A platform thread built with the new builder, for comparison. */
    public static String describePlatformThread() throws InterruptedException {
        StringBuilder seen = new StringBuilder();
        Thread thread = Thread.ofPlatform().name("lesson-pt").daemon(true).start(() -> {
            Thread me = Thread.currentThread();
            seen.append(me.getName()).append(" virtual=").append(me.isVirtual());
        });
        thread.join();
        return seen.toString();
    }

    /** ThreadLocal works per virtual thread, as for platform threads. */
    public static List<String> threadLocalsAreIsolated() throws InterruptedException {
        ThreadLocal<String> user = new ThreadLocal<>();
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread a = Thread.startVirtualThread(() -> {
            user.set("alice");
            seen.add("a:" + user.get());
        });
        a.join();
        Thread b = Thread.startVirtualThread(() -> seen.add("b:" + user.get()));
        b.join();
        return seen;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 19, JEP 425] virtual threads");
        try {
            out.println(describeVirtualThread());
            out.println(describePlatformThread());
            out.println("factory names: " + factoryNames(3));
            out.println("10000 tasks x 100 ms on virtual threads -> completed " + runBlockingTasks(10_000, Duration.ofMillis(100)));
            out.println("setDaemon(false) on a virtual thread -> " + setDaemonFalse());
            out.println("thread locals: " + threadLocalsAreIsolated());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 19). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
