package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.parking.examples.Lab;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.pricing.PricingEngine;
import com.tutorials.parking.pricing.Quote;
import com.tutorials.parking.pricing.Tariff;
import com.tutorials.parking.ticket.IllegalTransitionException;
import com.tutorials.parking.ticket.PaidToken;
import com.tutorials.parking.ticket.Ticket;
import com.tutorials.parking.ticket.TicketState;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The ticket state machine, intent keys, paid tokens and the pricing rules.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TicketAndPricingTest {

    private final PricingEngine pricing = PricingEngine.standard(Tariff.standard());

    private static Ticket ticket() {
        return new Ticket("s1-T000001", "s1", Vehicle.car("AB12"), 0, Lab.at(9, 0), "E1", 1.0, null);
    }

    @Test
    void happyPathIssuedPayingPaidExited() {
        Ticket t = ticket();
        t.apply(s -> s.startPayment("k", "gate-1"));
        assertInstanceOf(TicketState.Paying.class, t.state());
        t.apply(s -> s.paymentSucceeded(Lab.at(10, 0)));
        assertInstanceOf(TicketState.Paid.class, t.state());
        t.apply(s -> s.exit(Lab.at(10, 5), "X1", 0, false));
        assertEquals("EXITED", t.state().name());
    }

    @Test
    void illegalTransitionsCarryAReason() {
        Ticket t = ticket();
        assertEquals("PAYMENT_REQUIRED", assertThrows(IllegalTransitionException.class,
                () -> t.apply(s -> s.exit(0, "X1", 700, false))).code());
        t.apply(s -> s.startPayment("k", "gate-1"));
        assertEquals("PAYMENT_IN_PROGRESS", assertThrows(IllegalTransitionException.class,
                () -> t.apply(s -> s.startPayment("k2", "gate-2"))).code());
        TicketState before = t.state();
        t.apply(s -> s.startPayment("ignored", "gate-1"));
        assertSame(before, t.state(), "the same request resumes its own payment");
        t.apply(s -> s.paymentSucceeded(0));
        t.apply(s -> s.exit(0, "X1", 0, false));
        assertEquals("ALREADY_EXITED", assertThrows(IllegalTransitionException.class,
                () -> t.apply(s -> s.exit(0, "X2", 0, false))).code());
        Ticket lost = ticket();
        lost.apply(TicketState::reportLost);
        assertEquals("PAYMENT_REQUIRED", assertThrows(IllegalTransitionException.class,
                () -> lost.apply(s -> s.exit(0, "X1", 3000, false))).code());
        Ticket voided = ticket();
        voided.apply(s -> s.voidTicket("duplicate"));
        assertEquals("VOIDED", assertThrows(IllegalTransitionException.class,
                () -> voided.apply(s -> s.exit(0, "X1", 0, false))).code());
    }

    @Test
    void sixteenThreadsExitingOneTicketOpenOneBarrier() throws Exception {
        for (int round = 0; round < 50; round++) {
            Ticket t = ticket();
            AtomicInteger opened = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
                for (int i = 0; i < 16; i++) {
                    String gate = "X" + i;
                    pool.submit(() -> {
                        go.await();
                        try {
                            t.apply(s -> s.exit(1, gate, 0, false));
                            opened.incrementAndGet();
                        } catch (IllegalTransitionException e) {
                            assertEquals("ALREADY_EXITED", e.code());
                        }
                        return null;
                    });
                }
                go.countDown();
            }
            assertEquals(1, opened.get());
        }
    }

    @Test
    void intentKeyChangesAfterAChargeOrADeclineButNotAfterATimeout() {
        Ticket t = ticket();
        String first = t.nextIntentKey();
        assertEquals("s1-T000001:pay-1", first);
        assertEquals(first, t.nextIntentKey(), "a timeout closes nothing: the retry reuses the key");
        t.recordDecline();
        assertEquals("s1-T000001:pay-2", t.nextIntentKey());
        t.recordPayment(700);
        assertEquals("s1-T000001:pay-3", t.nextIntentKey());
        assertEquals(1, t.payments());
    }

    @Test
    void paidTokensAreSignedPerTicketAndExpire() {
        PaidToken p = new PaidToken("secret");
        String token = p.sign("s1-T1", 1_000);
        assertEquals(true, p.valid("s1-T1", token, 999));
        assertEquals(false, p.valid("s1-T1", token, 1_001));
        assertEquals(false, p.valid("s1-T2", token, 999), "a token is bound to its ticket");
        assertEquals(false, p.valid("s1-T1", "999999999." + token.split("\\.")[1], 999), "the expiry is signed");
        assertEquals(false, new PaidToken("other").valid("s1-T1", token, 999));
    }

    private Quote price(int h1, int m1, int h2, int m2) {
        return pricing.price(Lab.at(h1, m1), Lab.at(h2, m2), 0, false, 0, 1.0, false, 0);
    }

    @Test
    void graceTiersAndDailyCap() {
        assertEquals(0, price(9, 0, 9, 10).totalMinor());
        assertEquals(400, price(9, 0, 9, 11).totalMinor());
        assertEquals(700, price(9, 0, 11, 0).totalMinor());
        assertEquals(1250, price(9, 0, 13, 0).totalMinor());
        assertEquals(2400, price(9, 0, 30, 0).totalMinor(), "21 h is capped at the daily maximum");
        assertEquals(2400 + 1750, price(9, 0, 39, 0).totalMinor(), "30 h: one capped day plus 6 h");
    }

    @Test
    void nightFlatRateOnlyWhenOutByEightAndOnlyWhenCheaper() {
        assertEquals(900, price(19, 0, 31, 30).totalMinor());
        assertEquals(2400, price(19, 0, 33, 15).totalMinor());
        assertEquals(700, price(19, 0, 21, 0).totalMinor(), "a short evening stay pays the hourly price");
        assertEquals(900, price(25, 30, 31, 0).totalMinor(), "an entry after midnight counts as night too");
    }

    @Test
    void lostTicketEnergySurgeAndReservation() {
        assertEquals(3000, pricing.price(Lab.at(9, 0), Lab.at(10, 0), 0, true, 0, 1.0, false, 0).totalMinor());
        assertEquals(2400 + 1750, pricing.price(Lab.at(9, 0), Lab.at(39, 0), 0, true, 0, 1.0, false, 0).totalMinor(),
                "a lost ticket pays at least the fee; a long stay pays more");
        assertEquals(1000 + 770, pricing.price(Lab.at(9, 0), Lab.at(12, 0), 0, false, 22, 1.0, false, 0).totalMinor());
        assertEquals(1300, pricing.price(Lab.at(9, 0), Lab.at(11, 30), 0, false, 0, 1.3, false, 0).totalMinor());
        assertEquals(900, pricing.price(Lab.at(9, 0), Lab.at(11, 0), 0, false, 0, 1.0, true, 0).totalMinor());
        Tariff t = Tariff.standard();
        assertEquals(1.0, t.surgeFor(0.69));
        assertEquals(1.15, t.surgeFor(0.70));
        assertEquals(1.5, t.surgeFor(0.99));
    }

    @Test
    void aSiteInAnotherTimeZonePricesNightsInLocalTime() {
        // 17:00 UTC is 19:00 at UTC+2: a night entry there, a day entry in London
        Quote local = pricing.price(Lab.at(17, 0), Lab.at(29, 0), 120, false, 0, 1.0, false, 0);
        Quote utc = pricing.price(Lab.at(17, 0), Lab.at(29, 0), 0, false, 0, 1.0, false, 0);
        assertEquals(900, local.totalMinor());
        assertNotEquals(900, utc.totalMinor());
    }

    @Test
    void afterPayingTheDriverHasFifteenMinutesThenPaysOnlyTheOverstay() {
        Ticket t = ticket();
        t.apply(s -> s.startPayment(t.nextIntentKey(), "ps"));
        t.recordPayment(700);
        t.apply(s -> s.paymentSucceeded(Lab.at(11, 0)));
        assertEquals(0, pricing.quote(t, Lab.at(11, 14), 0, 0).dueMinor());
        Quote late = pricing.quote(t, Lab.at(11, 40), 0, 0);
        assertEquals(1000 - 700, late.dueMinor(), "priced to 11:25: 3 started hours, 700 already paid");
    }
}
