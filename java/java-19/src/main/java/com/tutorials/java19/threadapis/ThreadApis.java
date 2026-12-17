package com.tutorials.java19.threadapis;

import java.io.PrintStream;
import java.time.Duration;

/**
 * New in Java 19 (Standard, API): {@link Thread#join(Duration)}, {@link Thread#sleep(Duration)}
 * and {@link Thread#threadId()}; {@link Thread#getId()} deprecated.
 *
 * <p>These arrived with virtual threads (JEP 425) but are ordinary, final APIs in Java 19:
 * <ul>
 *   <li>{@code join(Duration)} returns {@code true} if the thread terminated within the time,
 *       instead of {@code join(long millis)} which returns nothing and forces a follow-up
 *       {@code isAlive()} check;</li>
 *   <li>{@code sleep(Duration)} replaces the millis/nanos pair;</li>
 *   <li>{@code threadId()} is a final method. {@code getId()} was overridable, so a subclass
 *       could lie about its id; it is deprecated in favour of {@code threadId()};</li>
 *   <li>{@link WrongThreadException} (new) is thrown when an object is used from a thread it
 *       is not confined to (for example a confined FFM memory session in Java 19).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ThreadApis {

    private ThreadApis() {
    }

    /** Starts a thread that sleeps for {@code work}, then joins it for at most {@code wait}. */
    public static boolean finishesWithin(Duration work, Duration wait) throws InterruptedException {
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(work); // Java 19: sleep(Duration)
            } catch (InterruptedException e) {
                // interrupted by the caller below: just end the thread
            }
        });
        worker.start();
        boolean finished = worker.join(wait); // Java 19: true if it terminated in time
        if (!finished) {
            worker.interrupt(); // clean up the still-sleeping worker
            worker.join();
        }
        return finished;
    }

    /** {@code threadId()} and the deprecated {@code getId()} return the same number. */
    @SuppressWarnings("deprecation")
    public static boolean idsAgree(Thread thread) {
        return thread.threadId() == thread.getId();
    }

    /**
     * Unlike {@code join(long)}, {@code join(Duration)} refuses a thread that was never
     * started: it throws {@link IllegalThreadStateException} instead of returning at once.
     *
     * @return the exception's simple name, or "no exception"
     */
    public static String joinUnstarted() throws InterruptedException {
        try {
            new Thread(() -> { }).join(Duration.ofSeconds(5));
            return "no exception";
        } catch (IllegalThreadStateException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough (durations chosen so the outcome is never close to the limit). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] Thread.join(Duration), Thread.sleep(Duration), threadId()");
        try {
            out.println("work 10 ms, wait 10 s  -> finished = " + finishesWithin(Duration.ofMillis(10), Duration.ofSeconds(10)));
            out.println("work 10 s,  wait 50 ms -> finished = " + finishesWithin(Duration.ofSeconds(10), Duration.ofMillis(50)));
            out.println("join(Duration) of an unstarted thread -> " + joinUnstarted());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        out.println("threadId() == getId() -> " + idsAgree(Thread.currentThread()));
        out.println("threadId() > 0 -> " + (Thread.currentThread().threadId() > 0));
        try {
            // A zero or negative duration means "do not sleep at all".
            Thread.sleep(Duration.ofMillis(-1));
            out.println("sleep(negative Duration) returns at once");
            Thread.currentThread().join((Duration) null);
        } catch (NullPointerException e) {
            out.println("join((Duration) null) -> NullPointerException");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
