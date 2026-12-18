package com.tutorials.parking.pricing;

import java.util.List;

/**
 * The standard rules, in the order the engine runs them.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rules {

    private Rules() {
    }

    /** @return grace, tiers, surge, daily cap, night, lost ticket, EV energy, reservation fee */
    public static List<PricingRule> standard() {
        return List.of(new Grace(), new HourlyTiers(), new Surge(), new DailyCap(), new NightFlat(), new LostTicket(),
                new EvEnergy(), new ReservationFee());
    }

    /** Short stays are free, unless the ticket was lost. */
    public static final class Grace implements PricingRule {
        @Override
        public String name() {
            return "grace";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (!c.lost && c.minutes <= t.graceMinutes()) {
                c.free = true;
                c.line(name(), c.minutes + " min, within the " + t.graceMinutes() + " min grace period", 0);
            }
        }
    }

    /** Tiered price per started hour, restarting every 24 hours. */
    public static final class HourlyTiers implements PricingRule {
        @Override
        public String name() {
            return "hourly";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (c.free) {
                return;
            }
            long days = Math.max(1, (c.minutes + 1_439) / 1_440);
            c.blocks = new long[(int) days];
            for (int d = 0; d < days; d++) {
                long mins = Math.min(1_440, c.minutes - d * 1_440L);
                long hours = (mins + 59) / 60;
                c.blocks[d] = t.tiered(Math.max(hours, 1));
            }
            c.line(name(), (c.minutes + 59) / 60 + " started hours over " + days + " day(s)", c.blocksTotal());
        }
    }

    /**
     * Multiplies the hourly price by the surge multiplier locked at entry. Read at entry, not at
     * exit: the driver saw it on the gate display, and a quote must not change while the car is
     * parked (bug test {@code bugSurgeReadAtExitChargedADriverForTheRushThatCameAfterThem}).
     */
    public static final class Surge implements PricingRule {
        @Override
        public String name() {
            return "surge";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (c.free || c.surge <= 1.0) {
                return;
            }
            long before = c.blocksTotal();
            for (int i = 0; i < c.blocks.length; i++) {
                c.blocks[i] = Math.round(c.blocks[i] * c.surge);
            }
            c.line(name(), "x" + c.surge + " (occupancy at entry)", c.blocksTotal() - before);
        }
    }

    /** No 24-hour block costs more than the daily cap. Applied after surge, so the cap is a promise. */
    public static final class DailyCap implements PricingRule {
        @Override
        public String name() {
            return "daily-cap";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (c.free) {
                return;
            }
            long before = c.blocksTotal();
            int capped = 0;
            for (int i = 0; i < c.blocks.length; i++) {
                if (c.blocks[i] > t.dailyCapMinor()) {
                    c.blocks[i] = t.dailyCapMinor();
                    capped++;
                }
            }
            if (capped > 0) {
                c.line(name(), "capped at " + t.dailyCapMinor() + " on " + capped + " day(s)", c.blocksTotal() - before);
            }
            c.parking = c.blocksTotal();
        }
    }

    /** Enter in the evening, leave by the morning: a flat price if it is cheaper. */
    public static final class NightFlat implements PricingRule {
        @Override
        public String name() {
            return "night";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (c.free || c.lost) {
                return;
            }
            int inHour = c.localHour(c.entryMillis);
            boolean eveningEntry = inHour >= t.nightStartHour() || inHour < t.nightEntryEndHour();
            if (!eveningEntry || c.minutes > 16 * 60) {
                return;
            }
            // the first local nightExitByHour:00 after entry (same day for an after-midnight entry)
            long entryLocal = Math.floorDiv(c.entryMillis, 60_000) + c.utcOffsetMinutes;
            long dayStart = Math.floorDiv(entryLocal, 1_440) * 1_440;
            long deadline = dayStart + (inHour >= t.nightStartHour() ? 1_440 : 0) + t.nightExitByHour() * 60L;
            long exitLocal = Math.floorDiv(c.exitMillis, 60_000) + c.utcOffsetMinutes;
            if (exitLocal <= deadline && t.nightFlatMinor() < c.parking) {
                c.line(name(), "night flat rate replaces " + c.parking, t.nightFlatMinor() - c.parking);
                c.parking = t.nightFlatMinor();
            }
        }
    }

    /** A lost ticket costs at least the lost-ticket fee (the entry time is taken from the plate camera). */
    public static final class LostTicket implements PricingRule {
        @Override
        public String name() {
            return "lost-ticket";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (!c.lost) {
                return;
            }
            if (c.parking < t.lostTicketMinor()) {
                c.line(name(), "lost ticket minimum " + t.lostTicketMinor(), t.lostTicketMinor() - c.parking);
                c.parking = t.lostTicketMinor();
            } else {
                c.line(name(), "lost ticket: time from the plate camera is above the minimum", 0);
            }
        }
    }

    /** Charging energy, never surged or capped. */
    public static final class EvEnergy implements PricingRule {
        @Override
        public String name() {
            return "ev-energy";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (c.kWh <= 0) {
                return;
            }
            c.energy = Math.round(c.kWh * t.evPerKwhMinor());
            c.line(name(), c.kWh + " kWh at " + t.evPerKwhMinor(), c.energy);
        }
    }

    /** The booking fee of a reservation. */
    public static final class ReservationFee implements PricingRule {
        @Override
        public String name() {
            return "reservation";
        }

        @Override
        public void apply(PricingContext c, Tariff t) {
            if (!c.reserved) {
                return;
            }
            c.fees += t.reservationFeeMinor();
            c.line(name(), "booking fee", t.reservationFeeMinor());
        }
    }
}
