package com.tutorials.java26.newapis;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.ByteOrder;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Small library additions in Java 26 (no JEP, each a few lines to use):
 * <ul>
 *   <li>{@link Duration#MIN} and {@link Duration#MAX}: the smallest and largest durations, for
 *       "no limit" defaults instead of magic numbers like {@code ofDays(36500)};</li>
 *   <li>{@link Instant#plusSaturating(Duration)}: adds a duration but clamps to
 *       {@code Instant.MIN}/{@code Instant.MAX} instead of throwing, so
 *       {@code now.plusSaturating(Duration.MAX)} is a safe "never expires" deadline;</li>
 *   <li>{@link UUID#ofEpochMillis(long)}: a version 7 UUID (RFC 9562) whose first 48 bits are a
 *       Unix-epoch millisecond timestamp and the rest random. Such ids sort by creation time,
 *       which keeps database B-tree indexes compact, unlike random version 4 ids;</li>
 *   <li>{@link Process} now has {@code close()} (it implements {@code Closeable}): closing
 *       closes its three pipes and then waits for the process to end, so a try-with-resources
 *       block cannot leak a child process or its file descriptors. A child that
 *       never ends blocks {@code close()} until the waiting thread is interrupted; only then is
 *       it destroyed forcibly;</li>
 *   <li>{@link ByteOrder} is now an {@code enum}, so it works in a {@code switch};</li>
 *   <li>{@link MemoryMXBean#getTotalGcCpuTime()}: CPU time all GC threads used, in nanoseconds
 *       (or -1 if not supported), to tell how much of the CPU the collector costs.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class NewApisExample {

    private NewApisExample() {
    }

    /**
     * A deadline that never overflows: with {@code plus} a huge timeout would throw
     * {@link ArithmeticException} (the seconds overflow); {@code plusSaturating} clamps instead.
     *
     * @param start the start instant
     * @param timeout how long to wait; may be {@link Duration#MAX}
     * @return start + timeout, clamped to the Instant range
     */
    public static Instant deadline(Instant start, Duration timeout) {
        return start.plusSaturating(timeout);
    }

    /**
     * Creates a time-ordered version 7 UUID.
     *
     * @param epochMillis milliseconds since 1970-01-01T00:00:00Z (0 to 2^48-1)
     * @return the UUID
     */
    public static UUID timeOrderedId(long epochMillis) {
        return UUID.ofEpochMillis(epochMillis);
    }

    /**
     * Reads the timestamp back out of a version 7 UUID (its top 48 bits).
     *
     * @param uuid a version 7 UUID
     * @return the embedded epoch milliseconds
     */
    public static long epochMillisOf(UUID uuid) {
        return uuid.getMostSignificantBits() >>> 16;
    }

    /**
     * Runs a child process inside try-with-resources; {@code close()} cleans it up.
     *
     * @return the exit code and whether the process was alive after the block
     */
    public static String runAndClose() {
        Process seen;
        int exit;
        try (Process process = new ProcessBuilder(
                java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-version")
                .redirectErrorStream(true)
                .start()) {
            seen = process;
            process.getInputStream().readAllBytes();
            exit = process.waitFor();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return "exit=" + exit + ", alive after close=" + seen.isAlive();
    }

    /**
     * {@link ByteOrder} in a switch (possible because it is an enum in Java 26).
     *
     * @param order a byte order
     * @return a description
     */
    public static String describe(ByteOrder order) {
        return switch (order) {
            case BIG_ENDIAN -> "big-endian (network order)";
            case LITTLE_ENDIAN -> "little-endian (x86, most ARM)";
        };
    }

    /**
     * GC CPU time of this JVM.
     *
     * @return nanoseconds, or -1 if the JVM cannot measure it
     */
    public static long gcCpuTimeNanos() {
        return ManagementFactory.getMemoryMXBean().getTotalGcCpuTime();
    }

    /**
     * Prints the walkthrough (fixed inputs, so the output is reproducible).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Small API additions in Java 26 ==");
        out.println("Duration.MAX = " + Duration.MAX.getSeconds() + " s + " + Duration.MAX.getNano() + " ns");
        out.println("Duration.MIN = " + Duration.MIN.getSeconds() + " s");
        Instant start = Instant.parse("2026-03-17T00:00:00Z");
        out.println("deadline(start, 30 s) = " + deadline(start, Duration.ofSeconds(30)));
        out.println("deadline(start, Duration.MAX) is Instant.MAX: " + deadline(start, Duration.MAX).equals(Instant.MAX));
        out.println("deadline(start, Duration.MIN) is Instant.MIN: " + deadline(start, Duration.MIN).equals(Instant.MIN));
        long releaseMillis = start.toEpochMilli();
        UUID id = timeOrderedId(releaseMillis);
        out.println("UUID.ofEpochMillis: version=" + id.version() + ", variant=" + id.variant()
                + ", timestamp back=" + Instant.ofEpochMilli(epochMillisOf(id)));
        List<UUID> ids = List.of(timeOrderedId(releaseMillis + 2), timeOrderedId(releaseMillis), timeOrderedId(releaseMillis + 1));
        out.println("v7 ids sort by time: " + ids.stream().sorted().map(NewApisExample::epochMillisOf)
                .map(ms -> ms - releaseMillis).toList());
        out.println("Process in try-with-resources: " + runAndClose());
        out.println("switch on ByteOrder.BIG_ENDIAN: " + describe(ByteOrder.BIG_ENDIAN));
        out.println("MemoryMXBean.getTotalGcCpuTime() gives nanoseconds or -1: " + (gcCpuTimeNanos() >= -1));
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
