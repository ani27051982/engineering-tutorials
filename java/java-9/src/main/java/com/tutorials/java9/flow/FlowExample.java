package com.tutorials.java9.flow;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Reactive Streams in the JDK: {@link Flow} and {@link SubmissionPublisher} (JEP 266
 * "More Concurrency Updates", Standard in Java 9).
 *
 * <p>{@code Flow} contains the four interfaces of the Reactive Streams specification, so that
 * libraries (RxJava, Reactor, Akka Streams, the JDK HTTP client) can interoperate:
 * <ul>
 *   <li>{@link Flow.Publisher}: produces items for subscribers.</li>
 *   <li>{@link Flow.Subscriber}: {@code onSubscribe}, {@code onNext}, {@code onError}, {@code onComplete}.</li>
 *   <li>{@link Flow.Subscription}: {@code request(n)} and {@code cancel()}. <strong>Back-pressure</strong>:
 *       a publisher may only send as many items as the subscriber requested, so a slow consumer is
 *       never flooded.</li>
 *   <li>{@link Flow.Processor}: both a subscriber and a publisher (a pipeline stage).</li>
 * </ul>
 * {@link SubmissionPublisher} is the one ready-made implementation: {@code submit(item)} blocks
 * when a subscriber's buffer is full, {@code offer} can drop instead, and {@code consume} is a
 * shortcut that returns a CompletableFuture. Delivery to one subscriber is in order.
 *
 * <p>Applications normally use a reactive library on top; this API is the common plumbing.
 *
 * @author Animesh Kumar Dubey
 */
public final class FlowExample {

    private FlowExample() {
    }

    /**
     * A subscriber that requests items in batches (back-pressure) and records everything it sees.
     */
    public static final class BatchingSubscriber implements Flow.Subscriber<String> {
        private final int batch;
        private final List<String> log = Collections.synchronizedList(new ArrayList<>());
        private final CountDownLatch done = new CountDownLatch(1);
        private Flow.Subscription subscription;
        private int receivedInBatch;

        /**
         * Creates a subscriber.
         *
         * @param batch how many items to request at a time, at least 1
         */
        public BatchingSubscriber(int batch) {
            if (batch < 1) {
                throw new IllegalArgumentException("batch must be >= 1");
            }
            this.batch = batch;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            this.subscription = s;
            log.add("subscribed, request(" + batch + ")");
            s.request(batch); // nothing flows until we ask
        }

        @Override
        public void onNext(String item) {
            log.add("item " + item);
            receivedInBatch++;
            if (receivedInBatch == batch) { // batch used up: ask for the next one
                receivedInBatch = 0;
                log.add("request(" + batch + ")");
                subscription.request(batch);
            }
        }

        @Override
        public void onError(Throwable t) {
            log.add("error " + t.getMessage());
            done.countDown();
        }

        @Override
        public void onComplete() {
            log.add("complete");
            done.countDown();
        }

        /**
         * Waits for completion or error.
         *
         * @return the log of signals in the order they arrived
         * @throws InterruptedException if interrupted while waiting
         */
        public List<String> awaitLog() throws InterruptedException {
            if (!done.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("publisher did not complete");
            }
            synchronized (log) {
                return new ArrayList<>(log);
            }
        }
    }

    /**
     * A Processor that transforms items: it subscribes upstream and republishes downstream,
     * reusing SubmissionPublisher for the publishing half.
     */
    public static final class TransformProcessor extends SubmissionPublisher<String>
            implements Flow.Processor<String, String> {
        private final Function<String, String> fn;
        private Flow.Subscription upstream;

        /**
         * Creates the processor.
         *
         * @param executor executor for downstream delivery
         * @param fn the transformation
         */
        public TransformProcessor(ExecutorService executor, Function<String, String> fn) {
            super(executor, Flow.defaultBufferSize());
            this.fn = fn;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            upstream = s;
            s.request(1);
        }

        @Override
        public void onNext(String item) {
            submit(fn.apply(item)); // blocks if downstream is slow: back-pressure propagates
            upstream.request(1);
        }

        @Override
        public void onError(Throwable t) {
            closeExceptionally(t);
        }

        @Override
        public void onComplete() {
            close(); // completes downstream subscribers
        }
    }

    /**
     * Publishes items to a batching subscriber.
     *
     * @param items the items
     * @param batch request size
     * @return the subscriber's signal log
     * @throws InterruptedException if interrupted
     */
    public static List<String> publishWithBackPressure(List<String> items, int batch) throws InterruptedException {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (SubmissionPublisher<String> publisher = new SubmissionPublisher<>(executor, Flow.defaultBufferSize())) {
            BatchingSubscriber subscriber = new BatchingSubscriber(batch);
            publisher.subscribe(subscriber);
            items.forEach(publisher::submit);
            publisher.close(); // try-with-resources would close too; explicit for clarity
            return subscriber.awaitLog();
        } finally {
            executor.shutdown();
        }
    }

    /**
     * Publisher -&gt; Processor (upper-case) -&gt; consume(), the CompletableFuture shortcut.
     *
     * @param items the items
     * @return the transformed items in order
     */
    public static List<String> pipeline(List<String> items) {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            SubmissionPublisher<String> source = new SubmissionPublisher<>(executor, Flow.defaultBufferSize());
            TransformProcessor upper = new TransformProcessor(executor, s -> s.toUpperCase(Locale.ROOT));
            source.subscribe(upper);
            List<String> received = Collections.synchronizedList(new ArrayList<>());
            CompletableFuture<Void> finished = upper.consume(received::add); // subscribes and requests all
            items.forEach(source::submit);
            source.close();
            finished.orTimeout(30, TimeUnit.SECONDS).join();
            synchronized (received) {
                return new ArrayList<>(received);
            }
        } finally {
            executor.shutdown();
        }
    }

    /**
     * A subscriber can be told about failures: closeExceptionally signals onError.
     *
     * @return the subscriber log
     * @throws InterruptedException if interrupted
     */
    public static List<String> failure() throws InterruptedException {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            SubmissionPublisher<String> publisher = new SubmissionPublisher<>(executor, Flow.defaultBufferSize());
            BatchingSubscriber subscriber = new BatchingSubscriber(10);
            publisher.subscribe(subscriber);
            publisher.submit("a");
            publisher.closeExceptionally(new IllegalStateException("upstream broke"));
            List<String> log = subscriber.awaitLog();
            // Items already buffered may or may not be delivered before the error; keep the stable parts.
            List<String> stable = new ArrayList<>();
            stable.add(log.get(0));
            stable.add(log.get(log.size() - 1));
            return stable;
        } finally {
            executor.shutdown();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Flow API / SubmissionPublisher (JEP 266, Standard in Java 9) ==");
        try {
            out.println("-- subscriber requesting 2 at a time --");
            for (String line : publishWithBackPressure(List.of("a", "b", "c", "d", "e"), 2)) {
                out.println("  " + line);
            }
            out.println("processor pipeline (upper-case): " + pipeline(List.of("flow", "is", "reactive")));
            out.println("closeExceptionally: " + failure());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("interrupted");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
