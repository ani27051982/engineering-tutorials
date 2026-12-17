package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test: a small order-processing pipeline built only from Java 21 standard features
 * working together: sealed interfaces + records model the events, a pattern switch with record
 * patterns and guards prices them, virtual threads process orders concurrently, and a sequenced
 * map keeps the results in arrival order with first/last access.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OrderPipelineIntegrationTest {

    /** The events an order can contain; sealed so the pricing switch is exhaustive. */
    sealed interface Line permits Item, Discount, Shipping {
    }

    /** A product line. */
    record Item(String sku, int quantity, long unitCents) implements Line {
    }

    /** A percentage discount on the order. */
    record Discount(int percent) implements Line {
    }

    /** Shipping with a destination; express costs more. */
    record Shipping(Destination to, boolean express) implements Line {
    }

    /** Where to ship. */
    record Destination(String country, String city) {
    }

    /** An order: id plus its lines. */
    record Order(String id, List<Line> lines) {
    }

    /** Price of one line (discounts are applied afterwards). */
    static long price(Line line) {
        return switch (line) {
            case Item(var sku, var qty, var unit) when qty >= 10 -> qty * unit * 9 / 10; // bulk price
            case Item(var sku, var qty, var unit) -> qty * unit;
            case Shipping(Destination(var country, var city), var express) when country.equals("DE") ->
                    express ? 900 : 0; // free standard shipping at home
            case Shipping(var to, var express) -> express ? 2500 : 1200;
            case Discount d -> 0;
        };
    }

    /** Total of an order in cents. */
    static long total(Order order) throws InterruptedException {
        long subtotal = 0;
        int discount = 0;
        for (Line line : order.lines()) {
            subtotal += price(line);
            if (line instanceof Discount(int percent)) {
                discount = Math.max(discount, percent); // best discount wins
            }
        }
        Thread.sleep(5); // pretend to call a tax service: blocking is cheap on a virtual thread
        return subtotal * (100 - discount) / 100;
    }

    /** Records + sealed types + pattern switch price each order on its own virtual thread; a sequenced collection keeps arrival order. */
    @Test
    void pricesOrdersConcurrentlyAndKeepsArrivalOrder() throws Exception {
        List<Order> orders = List.of(
                new Order("o-1", List.of(new Item("pen", 2, 150), new Shipping(new Destination("DE", "Berlin"), false))),
                new Order("o-2", List.of(new Item("paper", 10, 500), new Discount(10),
                        new Shipping(new Destination("FR", "Paris"), true))),
                new Order("o-3", List.of(new Item("ink", 1, 2000), new Discount(5), new Discount(20),
                        new Shipping(new Destination("DE", "Bonn"), true))));

        // One virtual thread per order; futures keep the submission order.
        List<Future<Long>> futures = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Order order : orders) {
                futures.add(executor.submit(() -> total(order)));
            }
        }
        SequencedMap<String, Long> totals = new LinkedHashMap<>();
        for (int i = 0; i < orders.size(); i++) {
            totals.put(orders.get(i).id(), futures.get(i).get());
        }

        assertEquals(300L, totals.get("o-1"));                      // 2*150 + free shipping
        assertEquals((4500L + 2500L) * 90 / 100, totals.get("o-2")); // bulk + express abroad, -10%
        assertEquals((2000L + 900L) * 80 / 100, totals.get("o-3"));  // best discount 20%
        assertEquals("o-1", totals.firstEntry().getKey());
        assertEquals("o-3", totals.lastEntry().getKey());
        // reversed view: most recent first, e.g. for an "latest orders" page
        assertEquals(List.of("o-3", "o-2", "o-1"), new ArrayList<>(totals.reversed().keySet()));
        // the most expensive order, found with a sequenced list sorted by value
        List<String> byValue = totals.entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByValue(Comparator.reverseOrder()))
                .map(java.util.Map.Entry::getKey).toList();
        assertEquals("o-2", byValue.getFirst());
    }
}
