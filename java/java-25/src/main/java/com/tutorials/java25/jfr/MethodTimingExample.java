package com.tutorials.java25.jfr;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import jdk.jfr.EventType;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * JDK Flight Recorder additions in Java 25, shown with the {@code jdk.jfr} API.
 *
 * <ul>
 *   <li><b>JEP 520, Method Timing and Tracing</b> (standard JFR feature): the new events
 *       {@code jdk.MethodTiming} (invocation count and min/avg/max time per method) and
 *       {@code jdk.MethodTrace} (one event per call, with stack trace) are switched on for
 *       selected methods with a {@code filter} setting such as {@code com.example.Foo::bar}.
 *       JFR instruments only those methods' bytecode, so there is no need for a profiler agent
 *       or hand-written timing code.</li>
 *   <li><b>JEP 509, CPU-time profiling</b> (experimental, Linux only): the new
 *       {@code jdk.CPUTimeSample} event samples threads by the CPU time they consume (using
 *       Linux CPU timers) instead of wall-clock intervals. This class only checks that the event
 *       type is registered; sampling output is not deterministic.</li>
 *   <li><b>JEP 518, cooperative sampling</b>: an internal change, the stack walking of JFR's
 *       execution sampler now happens at safepoints, which is safer. No API, documented only.</li>
 * </ul>
 *
 * <p>The problem JEP 520 solves: "how often is this method called and how long does it take in
 * production?" used to need a Java agent or log statements. Now it is a JFR setting, also usable
 * from the command line: {@code java '-XX:StartFlightRecording:jdk.MethodTiming#filter=Foo::bar' ...}.
 *
 * @author Animesh Kumar Dubey
 */
public final class MethodTimingExample {

    private MethodTimingExample() {
    }

    /**
     * The method we time. Recursive, so one top-level call produces several invocations:
     * {@code fib(3)} calls fib 5 times in total (fib3, fib2, fib1, fib0, fib1).
     *
     * @param n index, must not be negative
     * @return the n-th Fibonacci number
     */
    public static int fib(int n) {
        return n < 2 ? n : fib(n - 1) + fib(n - 2);
    }

    /**
     * Records {@code jdk.MethodTiming} for {@link #fib(int)} while calling {@code fib(n)}
     * {@code calls} times, and returns the invocation count JFR measured.
     *
     * @param calls how many top-level calls to make
     * @param n argument for each call
     * @return the largest "invocations" value found in the recording's MethodTiming events
     */
    public static long timedInvocations(int calls, int n) {
        String filter = MethodTimingExample.class.getName() + "::fib";
        try (Recording recording = new Recording()) {
            // The filter setting tells JFR which methods to instrument.
            recording.enable("jdk.MethodTiming").with("filter", filter);
            recording.start();
            for (int i = 0; i < calls; i++) {
                fib(n);
            }
            recording.stop();
            Path file = Files.createTempFile("method-timing", ".jfr");
            try {
                recording.dump(file);
                // JFR writes one MethodTiming event at the start (0 invocations) and one at the
                // end with the totals; take the largest count.
                return RecordingFile.readAllEvents(file).stream()
                        .filter(e -> e.getEventType().getName().equals("jdk.MethodTiming"))
                        .mapToLong(e -> e.getLong("invocations"))
                        .max()
                        .orElse(0);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Records {@code jdk.MethodTrace} for {@link #fib(int)} and returns the number of trace events,
     * one per invocation.
     *
     * @param n argument for one call of fib
     * @return number of MethodTrace events recorded for fib
     */
    public static long tracedCalls(int n) {
        String filter = MethodTimingExample.class.getName() + "::fib";
        try (Recording recording = new Recording()) {
            // threshold 0 ms: keep every call, however fast.
            recording.enable("jdk.MethodTrace").with("filter", filter).withThreshold(java.time.Duration.ZERO);
            recording.start();
            fib(n);
            recording.stop();
            Path file = Files.createTempFile("method-trace", ".jfr");
            try {
                recording.dump(file);
                List<RecordedEvent> events = RecordingFile.readAllEvents(file);
                return events.stream().filter(e -> e.getEventType().getName().equals("jdk.MethodTrace")).count();
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Whether this JVM knows a JFR event type (used to check that the Java 25 events exist).
     *
     * @param name e.g. "jdk.CPUTimeSample"
     * @return true if the event type is registered
     */
    public static boolean hasEventType(String name) {
        return FlightRecorder.getFlightRecorder().getEventTypes().stream().map(EventType::getName).anyMatch(name::equals);
    }

    /**
     * Prints the walkthrough; only counts are printed (timings vary run to run).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== JFR method timing and tracing (JEP 520), CPU-time sampling (JEP 509) ==");
        out.println("event types present: jdk.MethodTiming=" + hasEventType("jdk.MethodTiming")
                + " jdk.MethodTrace=" + hasEventType("jdk.MethodTrace")
                + " jdk.CPUTimeSample=" + hasEventType("jdk.CPUTimeSample"));
        out.println("5 calls of fib(3) -> jdk.MethodTiming invocations = " + timedInvocations(5, 3));
        out.println("1 call of fib(4)  -> jdk.MethodTrace events       = " + tracedCalls(4));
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
