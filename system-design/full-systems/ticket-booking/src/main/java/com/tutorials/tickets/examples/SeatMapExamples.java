// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import static com.tutorials.tickets.examples.World.MIN;
import static com.tutorials.tickets.examples.World.SEC;

import com.tutorials.tickets.catalog.City;
import com.tutorials.tickets.catalog.RowDef;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.OrphanRule;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Worked example 1: the catalogue, a seat map, the single-seat rule, the per-person cap
 * and hold expiry with the reaper and the change feed.
 *
 * @author Animesh Kumar Dubey
 */
final class SeatMapExamples {

    private SeatMapExamples() {
    }

    static Map<String, Object> run() {
        Map<String, Object> out = new LinkedHashMap<>();
        World w = new World();
        out.put("catalog", catalog(w));
        out.put("orphanRule", orphans(w));
        out.put("holdsAndExpiry", expiry());
        return out;
    }

    private static Map<String, Object> catalog(World w) {
        Map<String, Object> m = new LinkedHashMap<>();
        List<Object> cities = new ArrayList<>();
        for (City c : w.catalog.cities()) {
            cities.add(c.id() + " " + c.name() + " (" + c.region() + "): " + w.catalog.showsInCity(c.id()).size()
                    + " shows");
        }
        m.put("cities", cities);
        m.put("venues", w.catalog.venues().size());
        m.put("shows", w.catalog.shows().size());
        Screen cinema = w.catalog.screenOf("shw-mum-1");
        List<Object> layout = new ArrayList<>();
        for (RowDef r : cinema.rows()) {
            layout.add(r.label() + " " + r.category() + " " + r.priceMinor() / 100 + ".00 blocks "
                    + java.util.Arrays.toString(r.blocks()));
        }
        m.put("cinemaScreen", World.ordered("id", cinema.id(), "seats", cinema.capacity(), "rows", layout));
        Screen arena = w.catalog.screenOf("shw-concert");
        m.put("arena", World.ordered("id", arena.id(), "seats", arena.capacity(), "rows", arena.rows().size(),
                "seatIdExample", arena.seats().get(arena.capacity() - 1).id()));
        return m;
    }

    private static Map<String, Object> orphans(World w) {
        Screen screen = w.catalog.screenOf("shw-mum-1");
        Set<Integer> taken = new HashSet<>();
        for (String id : List.of("E5", "E10", "E11")) {
            taken.add(screen.seat(id).index());
        }
        List<Object> cases = new ArrayList<>();
        String[][] selections = {{"E7", "E8"}, {"E6", "E7"}, {"E8", "E9"}, {"E12", "E13"}, {"E13", "E14"},
            {"E2", "E3"}, {"E1", "E2"}, {"E3", "E4"}};
        for (String[] sel : selections) {
            int[] idx = new int[sel.length];
            for (int i = 0; i < sel.length; i++) {
                idx[i] = screen.seat(sel[i]).index();
            }
            int stranded = OrphanRule.check(screen, taken::contains, idx);
            cases.add(String.join(",", sel) + " -> " + (stranded < 0 ? "allowed"
                    : "refused: strands " + screen.seats().get(stranded).id()));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", "E has blocks 4 | 10 | 4 (E1-E4, E5-E14, E15-E18); E5, E10 and E11 are taken");
        m.put("cases", cases);
        // the same rule, through the hold service
        long now = 0;
        w.holds.hold("shw-mum-1", List.of("E5"), "u-a", now);
        HoldService.HoldResult r = w.holds.hold("shw-mum-1", List.of("E7", "E8"), "u-b", now);
        m.put("holdService", r.outcome() + ": " + r.detail());
        return m;
    }

    private static Map<String, Object> expiry() {
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = 10 * MIN;
        hc.maxSeatsPerUser = 6;
        World w = new World(hc);
        SeatMapCache cache = new SeatMapCache(w.holds, SEC, 100);
        String show = "shw-mum-1";
        List<Object> log = new ArrayList<>();
        HoldService.HoldResult a = w.holds.hold(show, List.of("F7", "F8", "F9", "F10"), "u-ana", 0);
        log.add(line(0, "u-ana holds F7-F10: " + a.outcome() + " " + a.token() + ", expires at 600.0 s"));
        HoldService.HoldResult b = w.holds.hold(show, List.of("F11", "F12", "F13"), "u-ana", 5 * SEC);
        log.add(line(5 * SEC, "u-ana asks for 3 more: " + b.outcome() + " (" + b.detail() + ")"));
        SeatMapCache.Snapshot s1 = cache.snapshot(show, 6 * SEC);
        log.add(line(6 * SEC, "seat map version " + s1.version() + ": " + SeatMapCache.counts(s1)));
        HoldService.HoldResult c = w.holds.hold(show, List.of("F8"), "u-ben", 599 * SEC);
        log.add(line(599 * SEC, "u-ben asks for F8: " + c.outcome()));
        log.add(line(600 * SEC, "F8 status (no reaper yet): " + w.holds.status(show,
                w.catalog.screenOf(show).seat("F8").index(), 600 * SEC) + " (expired holds read as free)"));
        long version = w.holds.version(show);
        int reaped = w.holds.reapExpired(603 * SEC);
        log.add(line(603 * SEC, "reaper removes " + reaped + " hold; change feed since version " + version + ": "
                + cache.deltasSince(show, version).size() + " seats published FREE"));
        HoldService.HoldResult d = w.holds.hold(show, List.of("F8", "F9"), "u-ben", 604 * SEC);
        log.add(line(604 * SEC, "u-ben holds F8, F9: " + d.outcome() + " " + d.token()));
        SeatMapCache.Snapshot s2 = cache.snapshot(show, 604 * SEC);
        log.add(line(604 * SEC, "seat map version " + s2.version() + ": " + SeatMapCache.counts(s2)));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ttlSec", hc.ttlMicros / SEC);
        m.put("maxSeatsPerPerson", hc.maxSeatsPerUser);
        m.put("log", log);
        m.put("rowF", w.map(show, 604 * SEC).get(5));
        m.put("holdCounters", w.holds.counters());
        return m;
    }

    static String line(long micros, String what) {
        return String.format(java.util.Locale.ROOT, "%8.1f s  %s", micros / 1e6, what);
    }
}
