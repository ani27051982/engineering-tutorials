// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import static com.tutorials.tickets.examples.SeatMapExamples.line;
import static com.tutorials.tickets.examples.World.SEC;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Worked example 5: a hold node crash (with and without a replica), a database failover
 * (synchronous and asynchronous replica), a payment provider outage, and the one place
 * where the design accepts stale data: the seat map.
 *
 * @author Animesh Kumar Dubey
 */
final class FailureExamples {

    private FailureExamples() {
    }

    static Map<String, Object> run() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("holdNodeCrash", List.of(crash(false), crash(true)));
        out.put("databaseFailover", List.of(failover(InventoryDb.Replication.ASYNC),
                failover(InventoryDb.Replication.SYNC)));
        out.put("paymentOutage", outage());
        out.put("staleSeatMap", staleMap());
        return out;
    }

    private static String showOn(World w, String node) {
        for (var s : w.catalog.shows()) {
            if (!s.hot() && w.router.nodeFor(s.id()).equals(node)) {
                return s.id();
            }
        }
        throw new IllegalStateException("no show on " + node);
    }

    static Map<String, Object> crash(boolean replicated) {
        HoldService.Config hc = new HoldService.Config();
        hc.replicated = replicated;
        World w = new World(hc);
        String show = showOn(w, "hold-1");
        List<Object> log = new ArrayList<>();
        HoldService.HoldResult h1 = w.holds.hold(show, List.of("C7", "C8"), "u-ana", 0);
        HoldService.HoldResult h2 = w.holds.hold(show, List.of("D7", "D8"), "u-ben", 0);
        HoldService.HoldResult h3 = w.holds.hold(show, List.of("G1", "G2", "G3", "G4"), "u-cai", 0);
        Booking a = w.bookings.start("u-ana", show, h1.token(), "k-ana", 2 * SEC).booking();
        Booking b = w.bookings.start("u-ben", show, h2.token(), "k-ben", 3 * SEC).booking();
        log.add(line(0, "Ana, Ben and Cai hold seats of " + show + " on hold-1; Ana and Ben start paying"));
        int lost = w.holds.crash("hold-1", 10 * SEC);
        log.add(line(10 * SEC, "hold-1 crashes: " + lost + " holds lost" + (replicated ? " (the replica took over)"
                : "")));
        HoldService.HoldResult during = w.holds.hold(show, List.of("A1"), "u-dev", 12 * SEC);
        log.add(line(12 * SEC, "Dev asks for A1: " + during.outcome()));
        if (!replicated) {
            w.holds.restart("hold-1", 20 * SEC);
            log.add(line(20 * SEC, "hold-1 restarts empty; SOLD reloads from the database"));
        }
        HoldService.HoldResult grab = w.holds.hold(show, List.of("D7", "D8"), "u-eve", 25 * SEC);
        log.add(line(25 * SEC, "Eve asks for D7, D8 (Ben's seats): " + grab.outcome()));
        BookingService.Started cai = null;
        String caiResult;
        try {
            cai = w.bookings.start("u-cai", show, h3.token(), "k-cai", 26 * SEC);
            caiResult = "booking " + cai.booking().id() + " started";
        } catch (BookingService.CheckoutException e) {
            caiResult = e.httpStatus() + " " + e.getMessage();
        }
        log.add(line(26 * SEC, "Cai starts checkout with the old hold: " + caiResult));
        w.bookings.runToEnd(a, () -> 30 * SEC);
        log.add(line(30 * SEC, "Ana's payment approved: " + a.status() + " (" + last(a) + ")"));
        w.bookings.runToEnd(b, () -> 31 * SEC);
        log.add(line(31 * SEC, "Ben's payment approved: " + b.status() + " (" + last(b) + ")"));
        BookingService.Audit audit = w.bookings.audit();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("replica", replicated);
        m.put("log", log);
        m.put("holdsLost", lost);
        m.put("refunded", (a.status().name().equals("REFUNDED") ? 1 : 0) + (b.status().name().equals("REFUNDED")
                ? 1 : 0));
        m.put("seatsSoldTwice", audit.seatsSoldTwice());
        m.put("paidNotConfirmed", audit.paidNotConfirmed());
        return m;
    }

    private static String last(Booking b) {
        if (b.reason() != null) {
            return b.reason();
        }
        for (String h : b.history()) {
            if (h.contains(" sold to ")) {
                return h.substring(h.indexOf(" s  ") + 4);
            }
        }
        return "";
    }

    static Map<String, Object> failover(InventoryDb.Replication mode) {
        InventoryDb db = new InventoryDb(mode, mode == InventoryDb.Replication.ASYNC ? 200_000 : 0);
        World w = new World(new HoldService.Config(), db, new BookingService.Config());
        String show = "shw-mum-1";
        List<Object> log = new ArrayList<>();
        HoldService.HoldResult h = w.holds.hold(show, List.of("H9", "H10"), "u-ana", 0);
        Booking a = w.bookings.start("u-ana", show, h.token(), "k-ana", 10_000).booking();
        w.bookings.runToEnd(a, () -> 50_000);
        log.add(line(50_000, "Ana's booking " + a.id() + " " + a.status() + " with " + a.tickets().size()
                + " signed tickets"));
        int lost = db.failover(100_000);
        String node = w.router.nodeFor(show);
        w.holds.crash(node, 100_000);
        w.holds.restart(node, 100_000);
        log.add(line(100_000, "the zone fails: the database fails over (" + lost + " writes lost) and " + node
                + " restarts, reloading SOLD from the new primary"));
        HoldService.HoldResult hb = w.holds.hold(show, List.of("H9", "H10"), "u-ben", SEC);
        log.add(line(SEC, "Ben asks for H9, H10: " + hb.outcome()));
        Booking b = null;
        if (hb.outcome() == HoldService.Outcome.HELD) {
            b = w.bookings.start("u-ben", show, hb.token(), "k-ben", 2 * SEC).booking();
            w.bookings.runToEnd(b, () -> 3 * SEC);
            log.add(line(3 * SEC, "Ben's booking " + b.id() + " " + b.status() + " with " + b.tickets().size()
                    + " signed tickets"));
        }
        int twoValid = 0;
        if (b != null) {
            for (Booking.Ticket t : a.tickets()) {
                for (Booking.Ticket u : b.tickets()) {
                    if (t.seatId().equals(u.seatId())) {
                        twoValid++;
                    }
                }
            }
        }
        BookingService.Audit audit = w.bookings.audit();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("replication", mode.name());
        m.put("lagMs", mode == InventoryDb.Replication.ASYNC ? 200 : 0);
        m.put("log", log);
        m.put("writesLost", lost);
        m.put("seatsWithTwoValidTickets", twoValid);
        m.put("confirmedWithoutTicketRows", audit.confirmedWithoutTickets());
        return m;
    }

    private static Map<String, Object> outage() {
        List<Object> cases = new ArrayList<>();
        cases.add(outageCase("the provider is down: every request is lost before it charges",
                PaymentGateway.Behavior.TIMEOUT_BEFORE_CHARGE));
        cases.add(outageCase("the provider charges but its first answer is lost on the way back",
                PaymentGateway.Behavior.TIMEOUT_AFTER_CHARGE));
        return World.ordered("cases", cases);
    }

    private static Map<String, Object> outageCase(String name, PaymentGateway.Behavior b) {
        World w = new World();
        String show = "shw-mum-2";
        HoldService.HoldResult h = w.holds.hold(show, List.of("B5", "B6"), "u-ana", 0);
        if (b == PaymentGateway.Behavior.TIMEOUT_AFTER_CHARGE) {
            w.gateway.script("bk-1", b);
        } else {
            w.gateway.script("bk-1", b, b, b);
        }
        Booking a = w.bookings.start("u-ana", show, h.token(), "k-ana", SEC).booking();
        w.bookings.runToEnd(a, () -> 5 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("case", name);
        m.put("status", a.status().name());
        m.put("history", a.history());
        m.put("charged", w.gateway.charged(a.id()));
        m.put("rowB", w.map(show, 6 * SEC).get(1));
        return m;
    }

    private static Map<String, Object> staleMap() {
        World w = new World();
        SeatMapCache cache = new SeatMapCache(w.holds, SEC, 1_000);
        String show = "shw-mum-1";
        List<Object> log = new ArrayList<>();
        SeatMapCache.Snapshot seen = cache.snapshot(show, 0);
        log.add(line(0, "Ana loads the seat map: version " + seen.version() + ", E7 shown "
                + seen.status()[w.catalog.screenOf(show).seat("E7").index()]));
        w.holds.hold(show, List.of("E7", "E8"), "u-ben", 200_000);
        log.add(line(200_000, "Ben holds E7, E8"));
        SeatMapCache.Snapshot cached = cache.snapshot(show, 400_000);
        log.add(line(400_000, "another reader gets the cached map: version " + cached.version() + ", E7 shown "
                + cached.status()[w.catalog.screenOf(show).seat("E7").index()] + " (TTL 1 s)"));
        HoldService.HoldResult a1 = w.holds.hold(show, List.of("E7", "E8"), "u-ana", 500_000);
        log.add(line(500_000, "Ana asks for E7, E8 from her map: " + a1.outcome() + " " + a1.conflicts()
                + " (the hold service is the check, so a stale map costs a retry, never a double sale)"));
        List<SeatMapCache.Delta> d = cache.deltasSince(show, seen.version());
        log.add(line(500_000, "with pushed changes Ana's map applies " + d.size() + " deltas and shows E7, E8 HELD"));
        HoldService.HoldResult a2 = w.holds.hold(show, List.of("E9", "E10"), "u-ana", 600_000);
        log.add(line(600_000, "Ana asks for E9, E10: " + a2.outcome()));
        SeatMapCache.Snapshot fresh = cache.snapshot(show, 1_100_000);
        log.add(line(1_100_000, "the cached map expires and is rebuilt: version " + fresh.version()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("log", log);
        m.put("rebuilds", cache.rebuilds());
        m.put("hits", cache.hits());
        return m;
    }
}
