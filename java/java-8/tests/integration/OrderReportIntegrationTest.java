package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a monthly order report built only from Java 8 features working together:
 * lambdas and method references, streams and collectors, Optional, Comparator combinators,
 * Map default methods and java.time with an injected fixed Clock.
 *
 * <p>This is what a typical Java 8 service method looks like: no loops, no nulls, no mutable
 * date objects, and fully deterministic because "now" comes from the Clock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OrderReportIntegrationTest {

    /** An order line; immutable, as Java 8 value classes should be. */
    static final class Order {
        final String id;
        final String customer;
        final LocalDate date;
        final long cents;
        final String coupon; // may be null in the data, exposed as Optional

        Order(String id, String customer, LocalDate date, long cents, String coupon) {
            this.id = id;
            this.customer = customer;
            this.date = date;
            this.cents = cents;
            this.coupon = coupon;
        }

        Optional<String> coupon() {
            return Optional.ofNullable(coupon);
        }
    }

    private static final List<Order> ORDERS = Arrays.asList(
            new Order("o1", "ada", LocalDate.of(2014, 3, 2), 12_000, "SPRING"),
            new Order("o2", "bob", LocalDate.of(2014, 3, 5), 4_500, null),
            new Order("o3", "ada", LocalDate.of(2014, 3, 17), 2_500, null),
            new Order("o4", "cy", LocalDate.of(2014, 2, 27), 9_900, "WINTER"),
            new Order("o5", "bob", LocalDate.of(2014, 3, 18), 30_000, "SPRING"));

    /** "Now" is fixed: the report always covers March 2014. */
    private final Clock clock = Clock.fixed(Instant.parse("2014-03-18T12:00:00Z"), ZoneOffset.UTC);

    /** Orders in the clock's current month. */
    private List<Order> thisMonth() {
        YearMonth month = YearMonth.now(clock);
        return ORDERS.stream().filter(o -> YearMonth.from(o.date).equals(month)).collect(Collectors.toList());
    }

    @Test
    void revenuePerCustomerForCurrentMonth() {
        Map<String, Long> revenue = thisMonth().stream()
                .collect(Collectors.groupingBy(o -> o.customer, TreeMap::new, Collectors.summingLong(o -> o.cents)));
        assertEquals("{ada=14500, bob=34500}", revenue.toString()); // cy only ordered in February
    }

    @Test
    void topCustomerUsesComparatorAndOptional() {
        Map<String, Long> revenue = new TreeMap<>();
        thisMonth().forEach(o -> revenue.merge(o.customer, o.cents, Long::sum)); // Map.merge default method
        String top = revenue.entrySet().stream()
                .max(Map.Entry.<String, Long>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .orElse("nobody");
        assertEquals("bob", top);
    }

    @Test
    void couponUsageCountsOptionalValues() {
        Map<String, Long> coupons = ORDERS.stream()
                .map(Order::coupon)
                .filter(Optional::isPresent)   // Java 8 has no Optional.stream(); that arrived in 9
                .map(Optional::get)
                .collect(Collectors.groupingBy(c -> c, TreeMap::new, Collectors.counting()));
        assertEquals("{SPRING=2, WINTER=1}", coupons.toString());
    }

    @Test
    void formattedReportLinesSortedByDateThenAmountDescending() {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd MMM", Locale.US);
        List<String> lines = thisMonth().stream()
                .sorted(Comparator.comparing((Order o) -> o.date).thenComparing(o -> o.cents, Comparator.reverseOrder()))
                .map(o -> String.format(Locale.ROOT, "%s %-3s %8.2f %s", o.date.format(fmt), o.customer, o.cents / 100.0,
                        o.coupon().orElse("-")))
                .collect(Collectors.toList());
        assertEquals(Arrays.asList(
                "02 Mar ada   120.00 SPRING",
                "05 Mar bob    45.00 -",
                "17 Mar ada    25.00 -",
                "18 Mar bob   300.00 SPRING"), lines);
    }

    @Test
    void daysSinceLastOrderPerCustomer() {
        LocalDate today = LocalDate.now(clock);
        Map<String, Long> idleDays = ORDERS.stream().collect(Collectors.toMap(o -> o.customer,
                o -> ChronoUnit.DAYS.between(o.date, today), Math::min, TreeMap::new));
        assertEquals("{ada=1, bob=0, cy=19}", idleDays.toString());
        assertFalse(idleDays.containsKey("dave"));
    }
}
