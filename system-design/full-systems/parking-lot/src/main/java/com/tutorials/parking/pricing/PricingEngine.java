package com.tutorials.parking.pricing;

import com.tutorials.parking.ticket.Ticket;
import com.tutorials.parking.ticket.TicketState;
import java.util.ArrayList;
import java.util.List;

/**
 * Prices a stay by running the rules in order. Pure: same inputs, same quote, so a quote shown
 * at the pay station is the quote charged at the exit a minute later (unless a new hour has
 * started, which the driver can see on the receipt).
 *
 * @author Animesh Kumar Dubey
 */
public final class PricingEngine {

    private final Tariff tariff;
    private final List<PricingRule> rules;

    /**
     * @param tariff prices
     * @param rules  rules in order
     */
    public PricingEngine(Tariff tariff, List<PricingRule> rules) {
        this.tariff = tariff;
        this.rules = new ArrayList<>(rules);
    }

    /**
     * @param tariff prices
     * @return an engine with the standard rules
     */
    public static PricingEngine standard(Tariff tariff) {
        return new PricingEngine(tariff, Rules.standard());
    }

    /** @return the tariff */
    public Tariff tariff() {
        return tariff;
    }

    /**
     * Prices a stay.
     *
     * @param entryMillis      entry
     * @param exitMillis       exit
     * @param utcOffsetMinutes site offset
     * @param lost             lost ticket
     * @param kWh              charging energy
     * @param surge            multiplier locked at entry
     * @param reserved         from a reservation
     * @param paidMinor        already paid
     * @return the quote
     */
    public Quote price(long entryMillis, long exitMillis, int utcOffsetMinutes, boolean lost, double kWh, double surge,
                       boolean reserved, long paidMinor) {
        PricingContext c = new PricingContext(entryMillis, exitMillis, utcOffsetMinutes, lost, kWh, surge, reserved);
        for (PricingRule r : rules) {
            r.apply(c, tariff);
        }
        long total = c.parking + c.energy + c.fees;
        return new Quote(c.minutes, surge, c.parking, c.energy, c.fees, total, paidMinor, Math.max(0, total - paidMinor),
                List.copyOf(c.lines));
    }

    /**
     * What a ticket owes now. A ticket paid at a pay station owes nothing while it is within
     * the paid grace period; after it, the stay is priced to now minus that grace period, so
     * the walk to the car is never charged.
     *
     * @param t                ticket
     * @param nowMillis        now
     * @param utcOffsetMinutes site offset
     * @param kWh              charging energy
     * @return the quote
     */
    public Quote quote(Ticket t, long nowMillis, int utcOffsetMinutes, double kWh) {
        return quote(t, t.state(), nowMillis, utcOffsetMinutes, kWh);
    }

    /**
     * What a ticket owes now if it were in state {@code s}. A ticket in PAYING is priced from
     * the state it was in before the payment started, so a payment in flight never changes the
     * price.
     *
     * @param t                ticket
     * @param s                state to price from
     * @param nowMillis        now
     * @param utcOffsetMinutes site offset
     * @param kWh              charging energy
     * @return the quote
     */
    public Quote quote(Ticket t, TicketState s, long nowMillis, int utcOffsetMinutes, double kWh) {
        if (s instanceof TicketState.Paying p) {
            s = p.before();
        }
        boolean lost = s instanceof TicketState.Lost;
        long until = nowMillis;
        if (s instanceof TicketState.Paid paid) {
            long graceEnd = paid.paidAtMillis() + tariff.paidGraceMinutes() * 60_000L;
            until = nowMillis <= graceEnd ? Math.min(nowMillis, paid.paidAtMillis()) : nowMillis - tariff.paidGraceMinutes() * 60_000L;
        }
        return price(t.entryMillis(), Math.max(until, t.entryMillis()), utcOffsetMinutes, lost, kWh, t.surge(),
                t.reservationId() != null, t.paidMinor());
    }
}
