package com.tutorials.java11.jfr;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Java Flight Recorder (JEP 328): open-sourced and free to use from Java 11 on.
 *
 * <p>JFR is a low-overhead event recorder built into the JVM. It records GC, JIT, locking, I/O and
 * thread events, and applications can add their own events with the {@code jdk.jfr} API:
 * <ol>
 *   <li>Declare a class that extends {@link Event}; its fields become the event's data.</li>
 *   <li>{@code new MyEvent()}, set fields, {@code begin()}/{@code end()} (optional, for a duration)
 *       and {@code commit()}. When no recording is running, commit is almost free.</li>
 *   <li>Record with {@link Recording} (in code) or from outside with
 *       {@code java -XX:StartFlightRecording=duration=30s,filename=app.jfr ...} or
 *       {@code jcmd <pid> JFR.start}.</li>
 *   <li>Read a {@code .jfr} file with {@link RecordingFile} (or the {@code jfr} tool, or JDK
 *       Mission Control).</li>
 * </ol>
 * Before Java 11 JFR was a commercial feature of the Oracle JDK only.
 *
 * <p>Status: JVM / tooling with a standard API (JEP 328).
 *
 * @author Animesh Kumar Dubey
 */
public final class FlightRecorderExample {

    private FlightRecorderExample() {
    }

    /**
     * A custom application event. The annotations give it a stable name and the labels shown in
     * Mission Control. Field types are limited to primitives, String, Thread and Class.
     *
     * @author Animesh Kumar Dubey
     */
    @Name("com.tutorials.java11.OrderPlaced")
    @Label("Order Placed")
    @Category({"Tutorial", "Orders"})
    @Description("An order was placed in the tutorial shop")
    public static final class OrderPlacedEvent extends Event {
        /** Business key of the order. */
        @Label("Order Id")
        public String orderId;

        /** Order value in cents (integers keep money exact). */
        @Label("Amount (cents)")
        public long amountCents;
    }

    /** "Business code": places an order and emits an event for it. */
    public static void placeOrder(String orderId, long amountCents) {
        OrderPlacedEvent event = new OrderPlacedEvent();
        event.begin(); // start of the timed section (optional)
        event.orderId = orderId;
        event.amountCents = amountCents;
        event.commit(); // records the event if a recording has it enabled, else does nothing
    }

    /**
     * Records the orders with a {@link Recording}, dumps it to a temporary {@code .jfr} file and
     * reads our events back, sorted by order id.
     *
     * @return lines {@code "orderId=amountCents"} for every recorded OrderPlaced event
     */
    public static List<String> recordOrders(List<String> orderIds) {
        Path file = null;
        try (Recording recording = new Recording()) {
            // Only enable our own event: a lean recording that is quick to write and read.
            recording.enable(OrderPlacedEvent.class);
            recording.start();
            long amount = 1000;
            for (String id : orderIds) {
                placeOrder(id, amount);
                amount += 250;
            }
            recording.stop();
            file = Files.createTempFile("java11-orders", ".jfr");
            recording.dump(file);
            return RecordingFile.readAllEvents(file).stream()
                    .filter(e -> e.getEventType().getName().equals("com.tutorials.java11.OrderPlaced"))
                    .map(FlightRecorderExample::describe)
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (file != null) {
                file.toFile().delete();
            }
        }
    }

    /** Turns one recorded event into {@code "orderId=amountCents"}. */
    private static String describe(RecordedEvent event) {
        return event.getString("orderId") + "=" + event.getLong("amountCents");
    }

    /** Prints the walkthrough; deterministic (event times and thread names are not printed). */
    public static void demo(PrintStream out) {
        out.println("[JVM / tooling in Java 11, JEP 328] Flight Recorder with a custom event");
        placeOrder("before-recording", 1); // no recording running: silently ignored
        List<String> events = recordOrders(List.of("A-1", "A-2", "A-3"));
        out.println("recorded OrderPlaced events: " + events);
        out.println("event name: com.tutorials.java11.OrderPlaced (set by @Name)");
        out.println("command line alternative: java -XX:StartFlightRecording=filename=app.jfr -cp ... Main");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
