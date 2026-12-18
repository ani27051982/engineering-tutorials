// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import com.tutorials.tickets.http.Json;
import com.tutorials.tickets.loadtest.FlashSaleSimulation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The worked examples of the README. Each runs on a virtual clock with fixed seeds and
 * returns a JSON-ready map; {@code make run-all} prints them and {@code make golden} writes
 * them to {@code tests/regression/golden/}.
 *
 * <ol>
 *   <li>{@code seat_map_and_orphans}: the catalogue, the single-seat rule, the per-person
 *       cap, hold expiry with the reaper and the change feed</li>
 *   <li>{@code seat_holds}: five ways to hold seats on one contended workload</li>
 *   <li>{@code booking_saga}: pay with an idempotency key, confirm, issue signed tickets;
 *       declines, lost answers, the expiry race and the gate</li>
 *   <li>{@code partitioning}: shows on hold nodes, a node joining, a hot show split by
 *       section</li>
 *   <li>{@code failures_and_consistency}: node crash, database failover, payment outage,
 *       stale seat maps</li>
 *   <li>{@code load_test}: the flash sale, one million people for 50,000 seats</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class Scenarios {

    private Scenarios() {
    }

    /** @return scenario name to a function that runs it */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>();
        s.put("seat_map_and_orphans", SeatMapExamples::run);
        s.put("seat_holds", SeatHoldExamples::run);
        s.put("booking_saga", BookingExamples::run);
        s.put("partitioning", PartitionExamples::run);
        s.put("failures_and_consistency", FailureExamples::run);
        s.put("load_test", Scenarios::loadTest);
        return s;
    }

    /**
     * Prints every scenario (or the ones named) as indented JSON.
     *
     * @param args optional scenario names
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            if (args.length > 0 && !List.of(args).contains(e.getKey())) {
                continue;
            }
            System.out.println("=== " + e.getKey() + " ===");
            System.out.println(Json.pretty(e.getValue().get()));
            System.out.println();
        }
    }

    static Map<String, Object> loadTest() {
        FlashSaleSimulation.Workload w = FlashSaleSimulation.Workload.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> wl = new LinkedHashMap<>();
        wl.put("people", w.humans);
        wl.put("bots", w.bots);
        wl.put("botIps", w.botIps);
        wl.put("seats", w.sections * w.rowsPerSection * w.seatsPerRow);
        wl.put("earlyShare", w.earlyShare);
        wl.put("earlyMedianSec", w.earlyMedianSec);
        wl.put("lateMeanSec", w.lateMeanSec);
        wl.put("webWorkers", w.workers);
        wl.put("seatMapMs", w.browseServiceMicros / 1000.0);
        wl.put("holdMs", w.holdServiceMicros / 1000.0);
        wl.put("checkoutMs", w.checkoutServiceMicros / 1000.0);
        wl.put("shedLimit", w.shedLimit);
        wl.put("thinkMedianSec", w.thinkMedianSec);
        wl.put("payMedianSec", w.payMedianSec);
        wl.put("abandonRate", w.abandonRate);
        wl.put("declineRate", w.declineRate);
        wl.put("holdTtlSec", w.holdTtlMicros / 1_000_000);
        wl.put("seatMapTtlSec", w.viewTtlMicros / 1e6);
        wl.put("pushDelayMs", w.pushDelayMicros / 1000);
        wl.put("admitPerSec", w.admitPerSec);
        wl.put("maxActive", w.maxActive);
        wl.put("seatCapPerAccount", w.seatCap);
        wl.put("perIpBurst", w.ipBurst);
        wl.put("perIpPerSec", w.ipRate);
        wl.put("seed", w.seed);
        out.put("workload", wl);
        out.put("timelineMarksSec", FlashSaleSimulation.MARKS_SEC);
        List<Object> rows = new ArrayList<>();
        for (FlashSaleSimulation.Result r : cachedResults()) {
            rows.add(row(r));
        }
        out.put("results", rows);
        return out;
    }

    private static List<FlashSaleSimulation.Result> cache;

    /** @return the flash-sale results, computed once per JVM (they take several seconds) */
    public static synchronized List<FlashSaleSimulation.Result> cachedResults() {
        if (cache == null) {
            cache = FlashSaleSimulation.runAll(FlashSaleSimulation.Workload.standard());
        }
        return cache;
    }

    static Map<String, Object> row(FlashSaleSimulation.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", r.config());
        m.put("seatsSold", r.seatsSold());
        m.put("sold90Sec", r.sold90Sec());
        m.put("soldAt", r.soldAt());
        m.put("peakSeatsPerSec", r.peakSeatsPerSec());
        m.put("avgSeatsPerSec", r.avgSeatsPerSec());
        m.put("orderKeptPct", r.orderKeptPct());
        m.put("peopleWithSeats", r.humansWithSeats());
        m.put("botSeatPct", r.botSeatPct());
        m.put("holdAttempts", r.holdAttempts());
        m.put("staleRefusals", r.staleRefusals());
        m.put("staleRefusalPct", r.staleRefusalPct());
        m.put("peopleShownAGoneSeat", r.staleUsers());
        m.put("checkoutP50Ms", r.checkoutP50Ms());
        m.put("checkoutP95Ms", r.checkoutP95Ms());
        m.put("checkoutP99Ms", r.checkoutP99Ms());
        m.put("browseShed", r.browseShed());
        m.put("checkoutShed", r.checkoutShed());
        m.put("timedOut", r.timedOut());
        m.put("rateLimited", r.rateLimited());
        m.put("gaveUp", r.gaveUp());
        m.put("toldSoldOut", r.soldOutTold());
        m.put("peakRequestsPerSec", r.peakRequestsPerSec());
        m.put("seatsSoldTwice", r.seatsSoldTwice());
        m.put("paidWithoutTickets", r.paidWithoutTickets());
        return m;
    }
}
