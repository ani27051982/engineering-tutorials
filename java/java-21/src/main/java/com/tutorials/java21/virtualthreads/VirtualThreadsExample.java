package com.tutorials.java21.virtualthreads;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Virtual threads (JEP 444, standard in Java 21): cheap threads managed by the JDK, so blocking
 * code can scale to many thousands of concurrent tasks without a thread pool.
 *
 * <p>A platform thread is a thin wrapper around an operating-system thread: each one reserves
 * a large stack and costs a kernel context switch, so servers cap them in a pool and fall back to
 * asynchronous code when they need more concurrency. A virtual thread is a {@link Thread} object
 * whose stack lives on the heap. When it blocks (sleep, socket read, {@code BlockingQueue.take},
 * {@code ReentrantLock.lock}) the JDK unmounts it from its <em>carrier</em> platform thread and
 * mounts another virtual thread there. Blocking becomes cheap, so the simple
 * one-thread-per-request style scales again.
 *
 * <p>Points shown below:
 * <ul>
 *   <li>{@link Thread#ofVirtual()} builder and {@link Thread#startVirtualThread(Runnable)};</li>
 *   <li>{@link Executors#newVirtualThreadPerTaskExecutor()}: one new virtual thread per task, no pool;</li>
 *   <li>10&nbsp;000 blocking tasks finishing in roughly the time of one;</li>
 *   <li>virtual threads are always daemon threads with normal priority;</li>
 *   <li>pinning: in Java 21 a virtual thread that blocks inside {@code synchronized} keeps its carrier
 *       busy ("pinned"), so long blocking sections should use {@link ReentrantLock} instead
 *       (Java 24, JEP 491, removed most of this limitation).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualThreadsExample {

    private VirtualThreadsExample() {
    }

    /**
     * Starts one virtual thread with the builder API, waits for it and reports what it saw.
     *
     * @return a description of the thread the task ran on ("virtual=true daemon=true name=greeter")
     * @throws InterruptedException if the calling thread is interrupted while joining
     */
    public static String runOnNamedVirtualThread() throws InterruptedException {
        // The task records facts about the thread it runs on; an array is a simple
        // way to carry a value out of a lambda.
        String[] seen = new String[1];
        Thread thread = Thread.ofVirtual()          // builder for virtual threads
                .name("greeter")                    // virtual threads have no name unless you give one
                .start(() -> {
                    Thread me = Thread.currentThread();
                    seen[0] = "virtual=" + me.isVirtual() + " daemon=" + me.isDaemon() + " name=" + me.getName();
                });
        // join() is the happens-before edge that makes seen[0] visible to this thread.
        thread.join();
        return seen[0];
    }

    /**
     * Runs {@code tasks} tasks that each block for {@code sleep} and returns their summed results.
     *
     * <p>With a platform thread pool of, say, 200 threads, 10&nbsp;000 tasks sleeping 50 ms would
     * take 10&nbsp;000 / 200 * 50 ms = 2.5 s. With one virtual thread per task they all sleep at the
     * same time, so the batch takes a fraction of a second (most of it starting the threads).
     *
     * @param tasks number of tasks to submit (must be positive)
     * @param sleep how long each task blocks
     * @return the sum of the task indexes 0..tasks-1, proving every task ran exactly once
     * @throws IllegalArgumentException if {@code tasks} is not positive
     * @throws InterruptedException     if interrupted while waiting for results
     * @throws ExecutionException       if a task failed
     */
    public static long sumWithManyBlockingTasks(int tasks, Duration sleep)
            throws InterruptedException, ExecutionException {
        if (tasks <= 0) {
            throw new IllegalArgumentException("tasks must be positive: " + tasks);
        }
        // try-with-resources: ExecutorService is AutoCloseable since Java 19; close() waits
        // for all submitted tasks, so no task can outlive this block.
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>(tasks);
            for (int i = 0; i < tasks; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    // Thread.sleep(Duration) blocks; on a virtual thread that just parks it
                    // and frees the carrier thread for other tasks.
                    Thread.sleep(sleep);
                    return index;
                }));
            }
            long sum = 0;
            for (Future<Integer> future : futures) {
                sum += future.get();
            }
            return sum;
        }
    }

    /**
     * Builds a {@link ThreadFactory} whose virtual threads are named {@code prefix0}, {@code prefix1}, ...
     * Useful for frameworks that accept a factory instead of an executor.
     *
     * @param prefix name prefix for the threads
     * @return a factory producing unstarted virtual threads
     */
    public static ThreadFactory namedFactory(String prefix) {
        // name(prefix, start) appends a counter that increments for every thread created.
        return Thread.ofVirtual().name(prefix, 0).factory();
    }

    /**
     * Shows the pinning-friendly way to guard a blocking section: a {@link ReentrantLock}.
     *
     * <p>Each of {@code workers} virtual threads takes the lock, sleeps briefly while holding it
     * and increments a shared counter. With {@code synchronized} instead, every sleeping holder
     * would pin its carrier in Java 21; with a {@code ReentrantLock} the waiting threads park and
     * release their carriers.
     *
     * @param workers number of virtual threads competing for the lock
     * @return the final counter value (equals {@code workers})
     * @throws InterruptedException if interrupted while waiting
     */
    public static int incrementUnderReentrantLock(int workers) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        AtomicInteger counter = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            threads.add(Thread.startVirtualThread(() -> {
                lock.lock();
                try {
                    // Blocking while holding a ReentrantLock does not pin the carrier.
                    Thread.sleep(1);
                    counter.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    lock.unlock();
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }
        return counter.get();
    }

    /**
     * Returns the priority and daemon status a virtual thread ends up with even if you try to change
     * them: virtual threads ignore {@code setPriority} and reject {@code setDaemon(false)}.
     *
     * @return "priority=5 daemon=true setDaemon(false) -> IllegalArgumentException"
     */
    public static String fixedThreadProperties() {
        Thread thread = Thread.ofVirtual().unstarted(() -> { });
        thread.setPriority(Thread.MAX_PRIORITY); // silently ignored for virtual threads
        String daemonResult;
        try {
            thread.setDaemon(false);              // virtual threads must stay daemon threads
            daemonResult = "accepted";
        } catch (IllegalArgumentException expected) {
            daemonResult = "IllegalArgumentException";
        }
        return "priority=" + thread.getPriority() + " daemon=" + thread.isDaemon()
                + " setDaemon(false) -> " + daemonResult;
    }

    /**
     * Prints a deterministic walkthrough (no timings, no thread ids) of the points above.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Virtual threads (standard in Java 21, JEP 444) ==");
        try {
            out.println("Thread.ofVirtual().name(\"greeter\").start(..) ran on: " + runOnNamedVirtualThread());
            out.println("10_000 tasks sleeping 20 ms each, sum of indexes = "
                    + sumWithManyBlockingTasks(10_000, Duration.ofMillis(20)));
            ThreadFactory factory = namedFactory("worker-");
            out.println("factory names: " + factory.newThread(() -> { }).getName() + ", "
                    + factory.newThread(() -> { }).getName());
            out.println("ReentrantLock counter with 50 virtual threads = " + incrementUnderReentrantLock(50));
            out.println("fixed properties: " + fixedThreadProperties());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
        out.println("Pinning note: prefer ReentrantLock over synchronized around long blocking calls in Java 21.");
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
