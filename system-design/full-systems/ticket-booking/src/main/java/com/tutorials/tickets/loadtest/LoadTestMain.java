// Author: Animesh Kumar Dubey
package com.tutorials.tickets.loadtest;

import java.util.List;
import java.util.Locale;

/**
 * {@code make load-test}: (a) the deterministic flash-sale simulation (same numbers on
 * every machine, also checked against {@code tests/regression/golden/load_test.json}) and
 * (b) a short real HTTP run whose speed depends on the machine and is only printed. Exits
 * with status 1 if any correctness check fails.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadTestMain {

    private LoadTestMain() {
    }

    /**
     * Entry point.
     *
     * @param args optional: HTTP clients and requests (defaults 8 and 4000)
     * @throws Exception if the HTTP run cannot start
     */
    public static void main(String[] args) throws Exception {
        FlashSaleSimulation.Workload w = FlashSaleSimulation.Workload.standard();
        System.out.printf(Locale.ROOT, "(a) Flash sale on a virtual clock: %,d people and %d bots (%d IP addresses) "
                        + "for %,d seats;%n    %.0f%% arrive in the first seconds (median %.0f s), the rest over "
                        + "minutes (mean %.0f s); %d web workers, seat map %.0f ms, hold %.0f ms, checkout %.0f ms;%n"
                        + "    think %.0f s, pay %.0f s (medians); %.0f%% abandon, %.0f%% declined; hold TTL %d min; "
                        + "waiting room admits %,.0f/s, %,d at once%n%n",
                w.humans, w.bots, w.botIps, w.sections * w.rowsPerSection * w.seatsPerRow, w.earlyShare * 100,
                w.earlyMedianSec, w.lateMeanSec, w.workers, w.browseServiceMicros / 1000.0,
                w.holdServiceMicros / 1000.0, w.checkoutServiceMicros / 1000.0, w.thinkMedianSec, w.payMedianSec,
                w.abandonRate * 100, w.declineRate * 100, w.holdTtlMicros / 60_000_000, w.admitPerSec, w.maxActive);
        long t0 = System.nanoTime();
        List<FlashSaleSimulation.Result> results = FlashSaleSimulation.runAll(w);
        double simSeconds = (System.nanoTime() - t0) / 1e9;
        System.out.printf(Locale.ROOT, "%-22s %7s %8s %8s %7s %7s %8s %8s %8s %9s %9s%n", "configuration", "sold",
                "90% at s", "seats/s", "order%", "bots%", "stale%", "stale ppl", "chk p99", "peak req/s",
                "shed");
        int soldTwice = 0;
        int withoutTickets = 0;
        for (FlashSaleSimulation.Result r : results) {
            System.out.printf(Locale.ROOT, "%-22s %,7d %8.0f %8.1f %7.1f %7.1f %8.1f %,8d %8.1f %,9d %,9d%n",
                    r.config(), r.seatsSold(), r.sold90Sec(), r.avgSeatsPerSec(), r.orderKeptPct(), r.botSeatPct(),
                    r.staleRefusalPct(), r.staleUsers(), r.checkoutP99Ms(), r.peakRequestsPerSec(),
                    r.browseShed() + r.checkoutShed());
            soldTwice += r.seatsSoldTwice();
            withoutTickets += r.paidWithoutTickets();
        }
        boolean bad = soldTwice != 0 || withoutTickets != 0;
        System.out.printf(Locale.ROOT, "    all rows together: seats sold twice %d, paid without tickets %d%n"
                + "    simulation wall time %.1f s%n%n", soldTwice, withoutTickets, simSeconds);

        int clients = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int requests = args.length > 1 ? Integer.parseInt(args[1]) : 4000;
        HttpLoadRun.Result http = HttpLoadRun.run(clients, requests);
        System.out.printf(Locale.ROOT, "(b) Real HTTP run (machine-dependent): %d clients, %d requests in %.2f s "
                        + "against 4 cinema shows and the concert's waiting room;%n    payment declines 5%% and "
                        + "times out 5%%; %d holds tried (%d taken), %d bookings (%d confirmed, %d declined, %d "
                        + "resent), %d seats sold;%n    %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d%n",
                clients, http.requests(), http.seconds(), http.holdsTried(), http.holdsTaken(), http.bookings(),
                http.confirmed(), http.declined(), http.replays(), http.seatsSold(), http.requestsPerSec(),
                http.p50Ms(), http.p95Ms(), http.p99Ms(), http.errors());
        if (bad) {
            System.out.println("FAIL: the simulation sold a seat twice or charged without tickets");
        }
        http.problems().forEach(p -> System.out.println("FAIL: " + p));
        if (bad || !http.problems().isEmpty()) {
            System.exit(1);
        }
        System.out.println("    correctness: OK (no unexpected status, no seat in two bookings, one ticket per seat "
                + "sold, resent bookings replayed, audit clean, metrics match)");
    }
}
