package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a tiny order system that uses Java 15's language features together:
 * records (preview) for the data, a sealed interface (preview) for the closed set of payment
 * kinds, pattern matching for instanceof (preview) to handle each kind, and a text block plus
 * {@code formatted()} (standard) to render the receipt.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class OrderReportIntegrationTest {

    /** Closed set of payment methods: the receipt code below handles exactly these three. */
    sealed interface Payment permits Card, Voucher, Cash {
    }

    /** Card payment; only the last four digits are kept. */
    record Card(String lastFour) implements Payment {
        Card {
            if (lastFour.length() != 4) {
                throw new IllegalArgumentException("need exactly 4 digits");
            }
        }
    }

    /** A voucher that pays part of the order. */
    record Voucher(String code, long valueCents) implements Payment {
    }

    /** Cash, with the amount handed over. */
    record Cash(long givenCents) implements Payment {
    }

    /** One order line. */
    record Line(String item, int quantity, long unitCents) {
        long totalCents() {
            return quantity * unitCents;
        }
    }

    /** The order: lines plus how it was paid. */
    record Order(int id, List<Line> lines, Payment payment) {
        Order {
            lines = List.copyOf(lines); // records are shallowly immutable: copy the list
        }

        long totalCents() {
            return lines.stream().mapToLong(Line::totalCents).sum();
        }
    }

    /** Explains the payment; the sealed interface guarantees these branches are complete. */
    static String paymentNote(Order order) {
        Payment p = order.payment();
        if (p instanceof Card card) {
            return "paid by card ****" + card.lastFour();
        } else if (p instanceof Voucher v && v.valueCents() >= order.totalCents()) {
            return "covered by voucher " + v.code();
        } else if (p instanceof Voucher v) {
            return "voucher " + v.code() + ", still due " + money(order.totalCents() - v.valueCents());
        } else if (p instanceof Cash cash) {
            return "cash, change " + money(cash.givenCents() - order.totalCents());
        }
        throw new IllegalStateException("unreachable: Payment is sealed");
    }

    static String money(long cents) {
        return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
    }

    /** Renders the receipt with a text block template. */
    static String receipt(Order order) {
        StringBuilder lines = new StringBuilder();
        for (Line line : order.lines()) {
            lines.append("%-6s %2d x %6s%n".formatted(line.item(), line.quantity(), money(line.unitCents())));
        }
        return """
            ORDER #%d
            %s------------------------
            TOTAL %s
            %s
            """.formatted(order.id(), lines, money(order.totalCents()), paymentNote(order))
                .replace(System.lineSeparator(), "\n");
    }

    @Test
    void cardReceipt() {
        Order order = new Order(7, List.of(new Line("tea", 2, 350), new Line("cake", 1, 425)), new Card("4242"));
        assertEquals("ORDER #7\n"
                + "tea     2 x   3.50\n"
                + "cake    1 x   4.25\n"
                + "------------------------\n"
                + "TOTAL 11.25\n"
                + "paid by card ****4242\n", receipt(order));
    }

    @Test
    void voucherAndCashBranches() {
        Order small = new Order(1, List.of(new Line("pen", 1, 100)), new Voucher("FREE", 500));
        assertEquals("covered by voucher FREE", paymentNote(small));
        Order big = new Order(2, List.of(new Line("book", 1, 2000)), new Voucher("TEN", 1000));
        assertEquals("voucher TEN, still due 10.00", paymentNote(big));
        Order cash = new Order(3, List.of(new Line("bun", 3, 120)), new Cash(500));
        assertEquals("cash, change 1.40", paymentNote(cash));
    }

    @Test
    void invalidDataIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Card("12"));
        assertThrows(NullPointerException.class, () -> new Order(1, null, new Cash(0)));
    }
}
