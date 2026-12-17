package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java14.currency.AccountingCurrencyExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample.Order;
import com.tutorials.java14.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java14.switchexpressions.SwitchExpressionsExample.Ticket;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A realistic small scenario with the STANDARD Java 14 features: a ticket office prices tickets
 * with switch expressions, publishes each sale and refund as a JFR event, a live monitor consumes
 * them through a {@code RecordingStream}, and the day's balance is printed in accounting format
 * (a negative balance in parentheses).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class TicketSalesIntegrationTest {

    /** Turns a sale into an event; refunds are negative amounts. */
    private static Order sale(Ticket ticket, int km, boolean refund) {
        int fare = SwitchExpressionsExample.fareInCents(ticket, km);
        return new Order(ticket.name(), refund ? -fare : fare);
    }

    /** Converts cents to the accounting-formatted US dollar string. */
    private static String dollars(long cents) {
        return AccountingCurrencyExample.accounting(BigDecimal.valueOf(cents, 2), Locale.US);
    }

    /** A normal day: sales minus one refund, all seen live by the monitor. */
    @Test
    void liveMonitorSeesEverySaleAndRefund() {
        List<Order> day = new ArrayList<>();
        day.add(sale(Ticket.SECOND, 50, false));   // 1200 + 500
        day.add(sale(Ticket.FIRST, 100, false));   // 2900 + 2500
        day.add(sale(Ticket.STAFF, 300, false));   // free
        day.add(sale(Ticket.SECOND, 50, true));    // refund of the first sale
        List<String> seen = EventStreamingExample.streamOrders(day, Duration.ofSeconds(30));
        assertEquals(List.of("SECOND=1700", "FIRST=5400", "STAFF=0", "SECOND=-1700"), seen);
        assertEquals("$54.00", dollars(EventStreamingExample.total(seen)));
    }

    /** A bad day: more refunds than sales, so the balance is shown in parentheses. */
    @Test
    void negativeBalanceInParentheses() {
        List<Order> day = List.of(sale(Ticket.SLEEPER, 0, false), sale(Ticket.FIRST, 40, true), sale(Ticket.FIRST, 40, true));
        long total = EventStreamingExample.total(EventStreamingExample.streamOrders(day, Duration.ofSeconds(30)));
        assertEquals(4500 - 2 * 3900, total);
        assertEquals("($33.00)", dollars(total));
    }
}
