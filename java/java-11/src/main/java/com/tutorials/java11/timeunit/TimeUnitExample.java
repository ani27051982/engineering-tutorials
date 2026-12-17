package com.tutorials.java11.timeunit;

import java.io.PrintStream;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;

/**
 * {@code TimeUnit.convert(Duration)} (Java 11): bridging the old concurrency time units and the
 * {@code java.time} API.
 *
 * <p>{@link TimeUnit} (Java 5) is what {@code ExecutorService.awaitTermination},
 * {@code Future.get}, {@code BlockingQueue.poll} etc. take; {@link Duration} (Java 8) is what modern
 * code stores in configuration. Java 9 added {@code TimeUnit.toChronoUnit()} and
 * {@code TimeUnit.of(ChronoUnit)}; Java 11 adds {@code unit.convert(Duration)} so a Duration can be
 * turned into "how many of this unit" in one call.
 *
 * <p>Like the other convert methods it <b>truncates</b> (1999 ms is 1 second) and <b>saturates</b>
 * (a value that does not fit in a long becomes {@code Long.MAX_VALUE} or {@code Long.MIN_VALUE}
 * instead of overflowing).
 *
 * <p>Status: Standard (new API in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class TimeUnitExample {

    private TimeUnitExample() {
    }

    /** How many whole {@code unit}s fit into {@code duration} (truncating toward zero). */
    public static long convert(Duration duration, TimeUnit unit) {
        return unit.convert(duration);
    }

    /**
     * Typical use: hand a configured Duration to an API that wants (long, TimeUnit).
     *
     * <p>Converting to the finest unit you need (here milliseconds) avoids losing precision.
     */
    public static String asTimeoutArguments(Duration timeout) {
        return TimeUnit.MILLISECONDS.convert(timeout) + ", TimeUnit.MILLISECONDS";
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11] TimeUnit.convert(Duration)");
        Duration ninetySeconds = Duration.ofSeconds(90);
        out.println("SECONDS.convert(PT1M30S) = " + convert(ninetySeconds, TimeUnit.SECONDS));
        out.println("MINUTES.convert(PT1M30S) = " + convert(ninetySeconds, TimeUnit.MINUTES) + " (truncated)");
        out.println("SECONDS.convert(PT1.999S) = " + convert(Duration.ofMillis(1999), TimeUnit.SECONDS));
        out.println("NANOSECONDS.convert(PT240000H) = " + convert(Duration.ofDays(10_000), TimeUnit.NANOSECONDS));
        out.println("NANOSECONDS.convert(PT24000000H) = " + convert(Duration.ofDays(1_000_000), TimeUnit.NANOSECONDS)
                + " (saturated to Long.MAX_VALUE)");
        out.println("SECONDS.convert(PT-1.5S) = " + convert(Duration.ofMillis(-1500), TimeUnit.SECONDS));
        out.println("awaitTermination(" + asTimeoutArguments(Duration.ofSeconds(2)) + ")");
        out.println("MINUTES.toChronoUnit() = " + TimeUnit.MINUTES.toChronoUnit()
                + ", TimeUnit.of(ChronoUnit.HOURS) = " + TimeUnit.of(ChronoUnit.HOURS));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
