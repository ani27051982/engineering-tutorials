package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a small order feed that combines several Java 9 additions the way a
 * real service would.
 *
 * <ol>
 *   <li>Orders arrive through a {@link SubmissionPublisher} (Flow API, JEP 266) and a subscriber
 *       pulls them with back-pressure ({@code request(1)} after each item).</li>
 *   <li>Each order is priced with a {@link CompletableFuture} that must answer within a deadline:
 *       {@code completeOnTimeout} supplies a fallback price for slow lookups.</li>
 *   <li>Customer tiers come from {@code Map.ofEntries} (JEP 269); missing customers fall back with
 *       {@code Optional.or}.</li>
 *   <li>The report groups by tier with {@code Collectors.filtering} and stops at an end-of-day
 *       marker with {@code takeWhile}.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OrderStreamIntegrationTest {

    /** Immutable customer directory (Java 9 collection factory). */
    private static final Map<String, String> TIERS = Map.ofEntries(
            Map.entry("ann", "gold"),
            Map.entry("bob", "silver"));

    /** A tiny order value type: who, what amount in cents. "EOD" marks end of day. */
    private static final class Order {
        final String customer;
        final long cents;

        Order(String customer, long cents) {
            this.customer = customer;
            this.cents = cents;
        }
    }

    /** Looks up a tier: directory first, then a "guest" default via Optional.or. */
    private static String tierOf(String customer) {
        return Optional.ofNullable(TIERS.get(customer))
                .or(() -> Optional.of("guest"))
                .get();
    }

    /** Prices an order asynchronously; "slow" customers never answer, so the fallback kicks in. */
    private static CompletableFuture<Long> price(Order o) {
        if (o.customer.startsWith("slow")) {
            // never completed: simulates a hung pricing service, so a short deadline is enough
            return new CompletableFuture<Long>().completeOnTimeout(0L, 100, TimeUnit.MILLISECONDS);
        }
        // A generous deadline: on a busy machine a real price must not lose to the fallback.
        return CompletableFuture.supplyAsync(() -> o.cents).completeOnTimeout(0L, 30, TimeUnit.SECONDS);
    }

    /** Subscriber that collects orders one at a time (back-pressure) until the publisher closes. */
    private static final class Collector implements Flow.Subscriber<Order> {
        final List<Order> received = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch done = new CountDownLatch(1);
        private Flow.Subscription subscription;

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(1); // ask for exactly one order
        }

        @Override
        public void onNext(Order item) {
            received.add(item);
            subscription.request(1); // and the next one only after handling this one
        }

        @Override
        public void onError(Throwable t) {
            done.countDown();
        }

        @Override
        public void onComplete() {
            done.countDown();
        }
    }

    @Test
    void endOfDayReportByTier() throws Exception {
        List<Order> feed = List.of(
                new Order("ann", 1200), new Order("bob", 300), new Order("zoe", 900),
                new Order("slow-sam", 5000), new Order("ann", 50),
                new Order("EOD", 0), new Order("bob", 999_999)); // arrives after end of day: ignored

        Collector collector = new Collector();
        try (SubmissionPublisher<Order> publisher = new SubmissionPublisher<>()) {
            publisher.subscribe(collector);
            feed.forEach(publisher::submit); // submit blocks when the subscriber's buffer is full
        } // close() sends onComplete after the buffered items
        assertTrue(collector.done.await(30, TimeUnit.SECONDS));

        // Keep everything before the end-of-day marker (takeWhile stops at the first EOD).
        List<Order> today = collector.received.stream()
                .takeWhile(o -> !o.customer.equals("EOD"))
                .collect(Collectors.toList());
        assertEquals(5, today.size());

        // Price all orders in parallel; each future has its own deadline.
        List<CompletableFuture<Long>> prices = today.stream().map(OrderStreamIntegrationTest::price)
                .collect(Collectors.toList());
        CompletableFuture.allOf(prices.toArray(new CompletableFuture<?>[0])).join();

        Map<String, List<Long>> bigByTier = new TreeMap<>();
        for (int i = 0; i < today.size(); i++) {
            bigByTier.computeIfAbsent(tierOf(today.get(i).customer), k -> new ArrayList<>()).add(prices.get(i).join());
        }
        // Collectors.filtering inside groupingBy keeps tiers with no big order as empty lists.
        Map<String, List<Long>> report = bigByTier.entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(v -> Map.entry(e.getKey(), v)))
                .collect(Collectors.groupingBy(Map.Entry::getKey, TreeMap::new,
                        Collectors.filtering(e -> e.getValue() >= 500,
                                Collectors.mapping(Map.Entry::getValue, Collectors.toList()))));

        assertEquals("{gold=[1200], guest=[900], silver=[]}", report.toString());
        // The slow guest got the fallback price 0 instead of blocking the report.
        assertEquals(List.of(900L, 0L), bigByTier.get("guest"));
    }
}
