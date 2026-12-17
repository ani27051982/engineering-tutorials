package com.tutorials.java14.jfrstreaming;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.consumer.RecordingStream;

/**
 * JFR event streaming (JEP 349, Java 14): consume Flight Recorder events WHILE they are recorded.
 *
 * <p>Before Java 14, JDK Flight Recorder data could only be read after a recording was dumped to
 * a file. JEP 349 adds {@code jdk.jfr.consumer.EventStream} and its in-process implementation
 * {@link RecordingStream}: register callbacks per event type, start the stream, and the callbacks
 * run on a JFR thread shortly after the events are committed (JFR flushes about once a second).
 * That turns JFR into a low-overhead source for live monitoring: GC pauses, CPU load, lock
 * contention, or your own custom events, as here.
 *
 * <p>The example defines two custom events: {@code OrderPlaced} carrying data, and a
 * {@code BatchDone} marker. The consumer collects every OrderPlaced event and the marker tells it
 * that everything committed before has been delivered (the stream is ordered by commit time),
 * which keeps the demo deterministic without sleeping.
 *
 * <p>Status: Standard (JEP 349, new API in Java 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class EventStreamingExample {

    /** Event name of {@link OrderPlaced}, used to subscribe. */
    public static final String ORDER_EVENT = "com.tutorials.java14.OrderPlaced";

    /** Event name of {@link BatchDone}. */
    public static final String DONE_EVENT = "com.tutorials.java14.BatchDone";

    private EventStreamingExample() {
    }

    /**
     * A custom JFR event: an order was placed. Fields become event fields; {@code @Name} gives the
     * stable name consumers subscribe to and {@code @Label} the human-readable one tools show.
     *
     * @author Animesh Kumar Dubey
     */
    @Name(ORDER_EVENT)
    @Label("Order Placed")
    @Category("Tutorial")
    public static final class OrderPlaced extends Event {
        /** Stock keeping unit of the item. */
        @Label("SKU")
        public String sku;

        /** Amount in cents. */
        @Label("Amount (cents)")
        public long amountCents;
    }

    /**
     * Marker event committed after a batch, so the consumer knows the batch is complete.
     *
     * @author Animesh Kumar Dubey
     */
    @Name(DONE_EVENT)
    @Label("Batch Done")
    @Category("Tutorial")
    public static final class BatchDone extends Event {
    }

    /**
     * One placed order, as the producer side describes it.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Order {
        private final String sku;
        private final long amountCents;

        /** Creates an order line. */
        public Order(String sku, long amountCents) {
            this.sku = sku;
            this.amountCents = amountCents;
        }

        /** The SKU. */
        public String sku() {
            return sku;
        }

        /** The amount in cents. */
        public long amountCents() {
            return amountCents;
        }
    }

    /** Producer side: one committed OrderPlaced event per order. Costs almost nothing if no one records. */
    public static void emit(Order order) {
        OrderPlaced event = new OrderPlaced();
        event.sku = order.sku();
        event.amountCents = order.amountCents();
        event.commit(); // goes to every running recording that enabled this event type
    }

    /**
     * Records the given orders through a live {@link RecordingStream} and returns what the
     * consumer saw, as "sku=amount" strings in commit order.
     *
     * @param timeout how long to wait for the stream to deliver the batch
     * @throws IllegalStateException if the batch is not delivered in time
     */
    public static List<String> streamOrders(List<Order> orders, Duration timeout) {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        try (RecordingStream stream = new RecordingStream()) {
            // Only our two events: enabling nothing else keeps the stream small and fast.
            stream.enable(OrderPlaced.class);
            stream.enable(BatchDone.class);
            // Callbacks run on the stream's own thread, one event at a time.
            stream.onEvent(ORDER_EVENT, event -> seen.add(event.getString("sku") + "=" + event.getLong("amountCents")));
            stream.onEvent(DONE_EVENT, event -> done.countDown());
            stream.startAsync(); // recording is on when this returns; events are delivered in the background

            orders.forEach(EventStreamingExample::emit);
            new BatchDone().commit();

            if (!done.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("JFR did not deliver the batch within " + timeout);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return new ArrayList<>(seen);
    }

    /** Sums the amounts of "sku=amount" strings, as a live dashboard would. */
    public static long total(List<String> seen) {
        return seen.stream().mapToLong(s -> Long.parseLong(s.substring(s.indexOf('=') + 1))).sum();
    }

    /** Prints the walkthrough; only event contents are printed (no timestamps or thread names). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 14, JEP 349] JFR event streaming with RecordingStream");
        List<Order> orders = List.of(new Order("BOOK-1", 1999), new Order("PEN-7", 250), new Order("LAMP-3", 4500));
        List<String> seen = streamOrders(orders, Duration.ofSeconds(30));
        out.println("events received while recording: " + seen);
        out.println("live total in cents: " + total(seen));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
