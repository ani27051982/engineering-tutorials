// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import static com.tutorials.tickets.examples.SeatMapExamples.line;
import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.PaymentGateway.Behavior;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.tickets.GateVerifier;
import com.tutorials.tickets.tickets.TicketSigner;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Worked example 3: the booking saga (hold, pay with an idempotency key, confirm, issue
 * tickets), its compensations, the race between hold expiry and a slow payment, the signed
 * tickets at the gate, and a cancelled booking whose seats are sold again.
 *
 * @author Animesh Kumar Dubey
 */
final class BookingExamples {

    private static final String SHOW = "shw-mum-1";

    private BookingExamples() {
    }

    static Map<String, Object> run() {
        Map<String, Object> out = new LinkedHashMap<>();
        World w = new World();
        Booking happy = happyPath(w, out);
        out.put("declinedCard", declined(w));
        Booking timedOut = timeout(w, out);
        out.put("expiryRace", List.of(
                race("fix: confirm only if the hold token still owns the seats", true, true, true),
                race("bug: confirm without the token check", false, true, true),
                race("bug: no token check, no conditional write, no unique ticket key", false, false, false)));
        out.put("gate", gate(w, happy, timedOut));
        out.put("cancelAndResale", cancelAndResale());
        BookingService.Audit a = w.bookings.audit();
        out.put("audit", World.ordered("bookings", a.bookings(), "seatsSoldTwice", a.seatsSoldTwice(),
                "confirmedWithoutTickets", a.confirmedWithoutTickets(), "paidNotConfirmed", a.paidNotConfirmed(),
                "chargedTwice", a.chargedTwice()));
        return out;
    }

    private static Booking happyPath(World w, Map<String, Object> out) {
        HoldService.HoldResult h = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ana", 0);
        Booking b = w.bookings.start("u-ana", SHOW, h.token(), "key-ana-1", 60 * SEC).booking();
        w.bookings.pay(b, 62 * SEC);
        w.bookings.confirm(b, 62 * SEC + 200_000);
        w.bookings.issue(b, 62 * SEC + 300_000);
        BookingService.Started again = w.bookings.start("u-ana", SHOW, h.token(), "key-ana-1", 63 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("booking", b.id());
        m.put("status", b.status().name());
        m.put("amountMinor", b.amountMinor());
        m.put("history", b.history());
        Booking.Ticket t = b.tickets().get(0);
        m.put("ticket", World.ordered("ticketId", t.ticketId(), "payload", TicketSigner.decode(t.qr()), "qrChars",
                t.qr().length(), "qr", t.qr()));
        m.put("clientRetrySameKey", "replay=" + again.replay() + ", booking " + again.booking().id() + " "
                + again.booking().status());
        m.put("rowE", w.map(SHOW, 63 * SEC).get(4));
        out.put("happyPath", m);
        return b;
    }

    private static Map<String, Object> declined(World w) {
        HoldService.HoldResult h = w.holds.hold(SHOW, List.of("F9", "F10"), "u-ben", 70 * SEC);
        w.gateway.script("bk-2", Behavior.DECLINE);
        Booking b = w.bookings.start("u-ben", SHOW, h.token(), "key-ben-1", 80 * SEC).booking();
        w.bookings.runToEnd(b, () -> 85 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("booking", b.id());
        m.put("status", b.status().name());
        m.put("history", b.history());
        m.put("rowF", w.map(SHOW, 85 * SEC).get(5));
        return m;
    }

    private static Booking timeout(World w, Map<String, Object> out) {
        HoldService.HoldResult h = w.holds.hold(SHOW, List.of("J5", "J6"), "u-cai", 90 * SEC);
        w.gateway.script("bk-3", Behavior.TIMEOUT_AFTER_CHARGE, Behavior.APPROVE);
        Booking b = w.bookings.start("u-cai", SHOW, h.token(), "key-cai-1", 95 * SEC).booking();
        w.bookings.runToEnd(b, () -> 100 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("booking", b.id());
        m.put("status", b.status().name());
        m.put("paymentAttempts", b.paymentAttempts());
        m.put("history", b.history());
        m.put("chargesForKey", w.gateway.chargedTwice().contains(b.id()) ? 2 : 1);
        // the same lost answer when the provider ignores idempotency keys
        World bad = new World();
        bad.gateway.honourIdempotencyKeys = false;
        HoldService.HoldResult h2 = bad.holds.hold(SHOW, List.of("J5", "J6"), "u-cai", 90 * SEC);
        bad.gateway.script("bk-1", Behavior.TIMEOUT_AFTER_CHARGE, Behavior.APPROVE);
        Booking b2 = bad.bookings.start("u-cai", SHOW, h2.token(), "key-cai-1", 95 * SEC).booking();
        bad.bookings.runToEnd(b2, () -> 100 * SEC);
        m.put("withoutIdempotencyKeys", "status " + b2.status() + ", bookings charged twice: "
                + bad.gateway.chargedTwice());
        out.put("paymentTimeout", m);
        return b;
    }

    /**
     * Ana's hold lapses while her bank is slow; Ben holds the same seats; then Ana's
     * payment is approved.
     */
    static Map<String, Object> race(String name, boolean tokenCheck, boolean conditional, boolean unique) {
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = 2 * MIN;
        hc.confirmChecksToken = tokenCheck;
        InventoryDb db = InventoryDb.sync();
        db.conditionalWrites = conditional;
        db.uniqueTickets = unique;
        BookingService.Config bc = new BookingService.Config();
        bc.paymentWindowMicros = 3 * MIN;
        World w = new World(hc, db, bc);
        List<Object> log = new ArrayList<>();
        HoldService.HoldResult ha = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ana", 0);
        log.add(line(0, "Ana holds E7, E8 (" + ha.token() + ")"));
        Booking a = w.bookings.start("u-ana", SHOW, ha.token(), "key-ana", MIN).booking();
        log.add(line(MIN, "Ana starts checkout " + a.id() + "; the hold now lasts to 240.0 s; her bank asks for"
                + " a one-time password"));
        HoldService.HoldResult hb = w.holds.hold(SHOW, List.of("E7", "E8"), "u-ben", 4 * MIN + 30 * SEC);
        log.add(line(4 * MIN + 30 * SEC, "Ana's hold has lapsed; Ben holds E7, E8: " + hb.outcome() + " ("
                + hb.token() + ")"));
        Booking b = w.bookings.start("u-ben", SHOW, hb.token(), "key-ben", 4 * MIN + 40 * SEC).booking();
        log.add(line(4 * MIN + 40 * SEC, "Ben starts checkout " + b.id()));
        steps(w, a, 5 * MIN);
        log.add(line(5 * MIN, "Ana's payment is approved: " + a.status()
                + (a.reason() == null ? "" : " (" + a.reason() + ")")));
        steps(w, b, 5 * MIN + 20 * SEC);
        log.add(line(5 * MIN + 20 * SEC, "Ben's payment is approved: " + b.status()
                + (b.reason() == null ? "" : " (" + b.reason() + ")")));
        BookingService.Audit audit = w.bookings.audit();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("variant", name);
        m.put("log", log);
        m.put("ana", a.status() + ", tickets " + a.tickets().size() + ", refunded " + w.gateway.refunded(a.id()));
        m.put("ben", b.status() + ", tickets " + b.tickets().size() + ", refunded " + w.gateway.refunded(b.id()));
        m.put("seatsSoldTwice", audit.seatsSoldTwice());
        m.put("seatsWithTwoValidTickets", twoTickets(a, b));
        return m;
    }

    private static int twoTickets(Booking a, Booking b) {
        int n = 0;
        for (Booking.Ticket t : a.tickets()) {
            for (Booking.Ticket u : b.tickets()) {
                if (t.seatId().equals(u.seatId())) {
                    n++;
                }
            }
        }
        return n;
    }

    private static void steps(World w, Booking b, long now) {
        w.bookings.pay(b, now);
        w.bookings.confirm(b, now);
        w.bookings.issue(b, now);
    }

    private static Map<String, Object> gate(World w, Booking happy, Booking cancelled) {
        Show show = w.catalog.show(SHOW);
        long doors = show.startsAtEpochS() - 30 * 60;
        Map<String, java.security.PublicKey> keys = Map.of(w.signer.keyId(), w.signer.publicKey());
        GateVerifier g1 = new GateVerifier("g1", SHOW, keys);
        GateVerifier g2 = new GateVerifier("g2", SHOW, keys);
        GateVerifier other = new GateVerifier("g1", "shw-mum-2", keys);
        String t1 = happy.tickets().get(0).qr();
        String t2 = happy.tickets().get(1).qr();
        List<Object> scans = new ArrayList<>();
        scans.add("g1 " + happy.tickets().get(0).ticketId() + " at doors: " + g1.scan(t1, doors));
        scans.add("g1 the same ticket again: " + g1.scan(t1, doors + 5));
        scans.add("g1 payload edited to seat E9, old signature: " + g1.scan(tamper(t1, "E7", "E9"), doors + 6));
        TicketSigner forger = new TicketSigner("k9", 99);
        scans.add("g1 signed with a key the gate does not know: " + g1.scan(forger.sign("bk-x-E9", SHOW, "E9",
                "bk-x", doors - 3_600, doors + 3_600), doors + 7));
        scans.add("gate of another show: " + other.scan(t2, doors));
        scans.add("g1 four hours before the show: " + g1.scan(t2, show.startsAtEpochS() - 4 * 3_600));
        scans.add("g1 and g2 offline, one ticket shown at both (a shared screenshot): g1 " + g1.scan(t2, doors + 10)
                + ", g2 " + g2.scan(t2, doors + 12));
        List<String> revoked = w.bookings.cancel(cancelled.id(), 200 * SEC);
        scans.add("booking " + cancelled.id() + " cancelled and refunded, tickets revoked " + revoked);
        List<String> dup1 = g1.sync(w.bookings.revokedTickets(), g2.scanLog());
        List<String> dup2 = g2.sync(w.bookings.revokedTickets(), g1.scanLog());
        scans.add("gates sync: duplicates g1 " + dup1 + ", g2 " + dup2);
        scans.add("g2 a revoked ticket after the sync: " + g2.scan(cancelled.tickets().get(0).qr(), doors + 20));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("doorsEpochSec", doors);
        m.put("scans", scans);
        return m;
    }

    /** Ana cancels, Ben buys the same seats; one gate has not heard of it yet. */
    private static Map<String, Object> cancelAndResale() {
        World w = new World();
        List<String> seats = List.of("E7", "E8");
        String ha = w.holds.hold(SHOW, seats, "u-ana", 0).token();
        Booking a = w.bookings.start("u-ana", SHOW, ha, "key-ana", 10 * SEC).booking();
        w.bookings.runToEnd(a, () -> 20 * SEC);
        Map<String, java.security.PublicKey> keys = Map.of(w.signer.keyId(), w.signer.publicKey());
        GateVerifier online = new GateVerifier("g1", SHOW, keys);
        GateVerifier offline = new GateVerifier("g2", SHOW, keys);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rowESold", w.map(SHOW, 60 * SEC).get(4));
        w.bookings.startCancel(a.id(), 100 * SEC);
        w.bookings.revoke(a, 100 * SEC + 100_000);
        w.bookings.refund(a, 100 * SEC + 400_000);
        w.bookings.free(a, 100 * SEC + 500_000);
        m.put("history", a.history().subList(3, a.history().size()));
        m.put("rowEAfterTheCancel", w.map(SHOW, 101 * SEC).get(4));
        m.put("cancelAgain", w.bookings.cancel(a.id(), 105 * SEC) + ", refunds "
                + w.gateway.counters().get("refunds"));
        HoldService.HoldResult hb = w.holds.hold(SHOW, seats, "u-ben", 110 * SEC);
        Booking b = w.bookings.start("u-ben", SHOW, hb.token(), "key-ben", 120 * SEC).booking();
        w.bookings.runToEnd(b, () -> 130 * SEC);
        m.put("ben", hb.outcome() + ", " + b.id() + " " + b.status() + " with "
                + b.tickets().stream().map(Booking.Ticket::ticketId).toList());
        long doors = w.catalog.show(SHOW).startsAtEpochS() - 30 * 60;
        String old = a.tickets().get(0).qr();
        String now = b.tickets().get(0).qr();
        online.sync(w.bookings.revokedTickets(), List.of());
        List<Object> scans = new ArrayList<>();
        scans.add("g1, synced since the cancel, the old bk-1-E7: " + online.scan(old, doors));
        scans.add("g1 the new bk-2-E7: " + online.scan(now, doors + 5));
        scans.add("g2, offline since before the cancel, the old bk-1-E8: "
                + offline.scan(a.tickets().get(1).qr(), doors + 10));
        scans.add("g2 the new bk-2-E8: " + offline.scan(b.tickets().get(1).qr(), doors + 15));
        offline.sync(w.bookings.revokedTickets(), online.scanLog());
        scans.add("g2 syncs, admitted although cancelled: " + offline.admittedThenRevoked());
        scans.add("g2 the old bk-1-E8 again: " + offline.scan(a.tickets().get(1).qr(), doors + 30));
        m.put("scans", scans);
        BookingService.Audit audit = w.bookings.audit();
        m.put("audit", World.ordered("seatsSold", w.db.soldTotal(), "seatsSoldTwice", audit.seatsSoldTwice(),
                "paidNotConfirmed", audit.paidNotConfirmed(), "seatsStuck", audit.seatsStuck()));
        return m;
    }

    private static String tamper(String qr, String from, String to) {
        int dot = qr.indexOf('.');
        String payload = new String(Base64.getUrlDecoder().decode(qr.substring(0, dot)), StandardCharsets.UTF_8);
        String changed = payload.replace("|" + from + "|", "|" + to + "|");
        return Base64.getUrlEncoder().withoutPadding().encodeToString(changed.getBytes(StandardCharsets.UTF_8))
                + qr.substring(dot);
    }
}
