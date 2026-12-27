package com.tutorials.parking.examples;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.AllocationStrategy;
import com.tutorials.parking.alloc.Allocator;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.FloorLockAllocator;
import com.tutorials.parking.alloc.NaiveAllocator;
import com.tutorials.parking.alloc.NearestEntranceStrategy;
import com.tutorials.parking.core.Clock;
import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.gate.GateController;
import com.tutorials.parking.http.Json;
import com.tutorials.parking.loadtest.LoadSimulation;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import com.tutorials.parking.partition.PartitionMap;
import com.tutorials.parking.pricing.PricingEngine;
import com.tutorials.parking.pricing.Quote;
import com.tutorials.parking.pricing.QuoteLine;
import com.tutorials.parking.pricing.Tariff;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import com.tutorials.parking.sim.ExitOutageSimulation;
import com.tutorials.parking.sim.SearchStalenessSimulation;
import com.tutorials.parking.sim.SensorSimulation;
import com.tutorials.parking.ticket.Ticket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The worked examples. Each one returns plain maps and lists; {@code make run} prints them and
 * {@code make golden} writes them to {@code tests/regression/golden/<name>.json}. Everything
 * runs on virtual clocks with fixed seeds, so the output is the same on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Scenarios {

    /** Seed of the examples. */
    public static final long SEED = 42L;

    private Scenarios() {
    }

    /** @return every example by name, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("fit_and_allocation", Scenarios::fitAndAllocation);
        m.put("concurrency", Scenarios::concurrency);
        m.put("pricing_and_lifecycle", Scenarios::pricingAndLifecycle);
        m.put("exit_payments", Scenarios::exitPayments);
        m.put("multi_site_search", Scenarios::multiSiteSearch);
        m.put("failures", Scenarios::failures);
        m.put("load_test", LoadSimulation::report);
        return m;
    }

    // ================================================================== 1. fit and allocation

    static SiteLayout smallSite() {
        return SiteLayout.uniform("s1", "Central Station", new GeoPoint(52.0, 5.0), 2, SiteLayout.standardFloor());
    }

    /** @return which spots each vehicle may use, and where each strategy puts the same cars */
    public static Map<String, Object> fitAndAllocation() {
        List<Vehicle> cars = List.of(
                new Vehicle("CAR1", VehicleType.CAR, false, false, false),
                new Vehicle("EV1", VehicleType.CAR, true, true, false),
                new Vehicle("EV2", VehicleType.CAR, true, false, false),
                new Vehicle("VAN1", VehicleType.VAN, false, false, false),
                new Vehicle("MOTO1", VehicleType.MOTORCYCLE, false, false, false),
                new Vehicle("PERMIT1", VehicleType.CAR, false, false, true));
        List<Object> fit = new ArrayList<>();
        for (Vehicle v : cars) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("vehicle", v.describe());
            List<String> order = new ArrayList<>();
            for (SpotType t : FitRules.preference(v)) {
                order.add(t.label());
            }
            row.put("allowedInPreferenceOrder", order);
            fit.add(row);
        }
        List<Object> strategies = new ArrayList<>();
        for (String name : List.of("nearest", "fill-floor", "ev-first", "spread")) {
            Garage g = new Garage(smallSite(), new VirtualClock(Lab.at(8, 0)), new EventBus());
            // floor 0 is busy: the 45 nearest compact bays and 6 of 8 chargers are taken
            prefill(g, 0, SpotType.COMPACT, 45);
            prefill(g, 0, SpotType.EV, 6);
            Allocator a = new CasAllocator(AllocationStrategy.named(name));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("strategy", name);
            List<String> placed = new ArrayList<>();
            int n = 0;
            for (Vehicle v : cars) {
                Allocation al = a.allocate(g, v, "T" + (++n), SpotState.OCCUPIED);
                placed.add(v.describe() + " -> " + (al.ok() ? g.info(al.spot()).id() + " (" + g.info(al.spot()).distanceM()
                        + " m)" : "none"));
            }
            row.put("placements", placed);
            strategies.add(row);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("garage", "2 floors x (8 motorcycle, 60 compact, 10 large, 8 EV, 4 accessible); floor 0 has its 45 "
                + "nearest compact bays and 6 of 8 chargers taken");
        m.put("fitRules", fit);
        m.put("strategies", strategies);
        return m;
    }

    private static void prefill(Garage g, int floor, SpotType t, int n) {
        int[] spots = g.spotsOn(floor, t);
        for (int i = 0; i < n && i < spots.length; i++) {
            g.compareAndSet(spots[i], g.slot(spots[i]), SpotState.OCCUPIED, "night-" + floor + t.label() + i);
        }
    }

    // ================================================================== 2. concurrency

    /** @return two gates racing for one spot, and two gates exiting one ticket */
    public static Map<String, Object> concurrency() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("naiveCheckThenSet", naiveRace());
        m.put("compareAndSet", casRace());
        m.put("perFloorLock", lockRace());
        m.put("naiveExit", naiveDoubleExit());
        m.put("ticketStateMachine", stateMachineExit());
        return m;
    }

    private static Garage oneFloor() {
        return new Garage(SiteLayout.uniform("s1", "Central Station", new GeoPoint(52.0, 5.0), 1,
                SiteLayout.standardFloor()), new VirtualClock(Lab.at(8, 0)), new EventBus());
    }

    private static Map<String, Object> naiveRace() {
        Garage g = oneFloor();
        List<String> trace = new ArrayList<>();
        AllocationStrategy nearest = new NearestEntranceStrategy();
        int[] b = new int[1];
        NaiveAllocator gateA = new NaiveAllocator(nearest, () -> {
            trace.add("gate E1 read: nearest free bay is F0-C-01");
            Allocation x = new NaiveAllocator(nearest).allocate(g, Vehicle.car("BBB222"), "T-B", SpotState.OCCUPIED);
            b[0] = x.spot();
            trace.add("gate E2 read and wrote: " + g.info(x.spot()).id() + " -> T-B");
        });
        Allocation a = gateA.allocate(g, Vehicle.car("AAA111"), "T-A", SpotState.OCCUPIED);
        trace.add("gate E1 wrote: " + g.info(a.spot()).id() + " -> T-A (no check at write time)");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trace", trace);
        m.put("spotOfA", g.info(a.spot()).id());
        m.put("spotOfB", g.info(b[0]).id());
        m.put("doubleAssignedSpots", g.doubleAssignments());
        m.put("ledger", g.doubleAssignmentLog());
        return m;
    }

    private static Map<String, Object> casRace() {
        Garage g = oneFloor();
        List<String> trace = new ArrayList<>();
        CasAllocator cas = new CasAllocator(new NearestEntranceStrategy());
        Vehicle va = Vehicle.car("AAA111");
        List<Allocator.Observed> plan = cas.plan(g, va, CasAllocator.CANDIDATES, Allocator.salt("T-A"));
        List<String> seen = new ArrayList<>();
        for (Allocator.Observed o : plan) {
            seen.add(g.info(o.spot()).id() + "@v" + o.seen().version());
        }
        trace.add("gate E1 read candidates " + String.join(", ", seen));
        Allocation b = cas.allocate(g, Vehicle.car("BBB222"), "T-B", SpotState.OCCUPIED);
        trace.add("gate E2 CAS " + g.info(b.spot()).id() + " v0 -> v1 ok (T-B)");
        Allocation a = cas.commit(g, plan, "T-A", SpotState.OCCUPIED);
        trace.add("gate E1 CAS " + g.info(plan.get(0).spot()).id() + " v0 failed (it is v1 now), CAS "
                + g.info(a.spot()).id() + " v0 -> v1 ok (T-A)");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trace", trace);
        m.put("spotOfA", g.info(a.spot()).id());
        m.put("spotOfB", g.info(b.spot()).id());
        m.put("lostRaces", a.conflicts());
        m.put("doubleAssignedSpots", g.doubleAssignments());
        return m;
    }

    private static Map<String, Object> lockRace() {
        Garage g = oneFloor();
        FloorLockAllocator lock = new FloorLockAllocator(new NearestEntranceStrategy());
        Allocation a = lock.allocate(g, Vehicle.car("AAA111"), "T-A", SpotState.OCCUPIED);
        Allocation b = lock.allocate(g, Vehicle.car("BBB222"), "T-B", SpotState.OCCUPIED);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trace", List.of("gate E1 takes the floor 0 lock, reads and claims " + g.info(a.spot()).id(),
                "gate E2 waits for the lock, then reads after E1's write and claims " + g.info(b.spot()).id()));
        m.put("doubleAssignedSpots", g.doubleAssignments());
        return m;
    }

    private static Map<String, Object> naiveDoubleExit() {
        ServiceConfig cfg = new ServiceConfig();
        cfg.exitStateCas = false;
        Lab lab = new Lab(cfg, Lab.at(9, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("DUP123"), null, "e-1").str("ticketId");
        lab.advanceMinutes(120);
        Response[] second = new Response[1];
        boolean[] once = {true};
        s.naiveExitHook(() -> {
            if (once[0]) {
                once[0] = false;
                second[0] = s.exit("s1", "X2", id, 0, "x2-1");
            }
        });
        Response first = s.exit("s1", "X1", id, 0, "x1-1");
        Ticket t = s.ticket(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gateX1", first.status() + " " + first.str("result") + " charged " + first.num("chargedMinor"));
        m.put("gateX2", second[0].status() + " " + second[0].str("result") + " charged " + second[0].num("chargedMinor"));
        m.put("chargesForTicket", t.payments());
        m.put("paidMinor", t.paidMinor());
        m.put("barriersOpened", s.exits(id));
        return m;
    }

    private static Map<String, Object> stateMachineExit() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        String id = s.enter("s1", "E1", Vehicle.car("DUP123"), null, "e-1").str("ticketId");
        lab.advanceMinutes(120);
        Response[] second = new Response[1];
        lab.scripted.hook(() -> second[0] = s.exit("s1", "X2", id, 0, "x2-1"));
        Response first = s.exit("s1", "X1", id, 0, "x1-1");
        Response third = s.exit("s1", "X2", id, 0, "x2-2");
        Ticket t = s.ticket(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gateX1", first.status() + " " + first.str("result") + " charged " + first.num("chargedMinor"));
        m.put("gateX2WhileX1Pays", second[0].status() + " " + second[0].str("error"));
        m.put("gateX2Again", third.status() + " " + third.str("error"));
        m.put("chargesForTicket", t.payments());
        m.put("paidMinor", t.paidMinor());
        m.put("barriersOpened", s.exits(id));
        m.put("finalState", t.state().name());
        return m;
    }

    // ================================================================== 3. pricing and lifecycle

    /** @return a tariff table, a ticket's life, and a reservation's life */
    public static Map<String, Object> pricingAndLifecycle() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tariff", "first 10 min free; 4.00 first hour, 3.00 hours 2 and 3, 2.50 after; cap 24.00 per 24 h; "
                + "night 9.00 flat (in 18:00 to 02:00, out by 08:00); lost ticket at least 30.00; EV 0.35/kWh; "
                + "surge x1.15/x1.30/x1.50 at 70/85/95% full, locked at entry; reservation 2.00");
        m.put("quotes", quotes());
        m.put("ticketLife", ticketLife());
        m.put("lostTicket", lostTicket());
        m.put("reservation", reservationLife());
        return m;
    }

    private static List<Object> quotes() {
        PricingEngine p = PricingEngine.standard(Tariff.standard());
        Tariff t = Tariff.standard();
        List<Object> rows = new ArrayList<>();
        rows.add(quoteRow("8 minutes", p.price(Lab.at(9, 0), Lab.at(9, 8), 0, false, 0, 1.0, false, 0)));
        rows.add(quoteRow("2 h 30", p.price(Lab.at(9, 0), Lab.at(11, 30), 0, false, 0, 1.0, false, 0)));
        rows.add(quoteRow("2 h 30, entered when 90% full", p.price(Lab.at(9, 0), Lab.at(11, 30), 0, false, 0,
                t.surgeFor(0.90), false, 0)));
        rows.add(quoteRow("30 h", p.price(Lab.at(9, 0), Lab.at(39, 0), 0, false, 0, 1.0, false, 0)));
        rows.add(quoteRow("19:00 to 07:30", p.price(Lab.at(19, 0), Lab.at(31, 30), 0, false, 0, 1.0, false, 0)));
        rows.add(quoteRow("19:00 to 09:15", p.price(Lab.at(19, 0), Lab.at(33, 15), 0, false, 0, 1.0, false, 0)));
        rows.add(quoteRow("lost ticket after 1 h", p.price(Lab.at(9, 0), Lab.at(10, 0), 0, true, 0, 1.0, false, 0)));
        rows.add(quoteRow("EV, 3 h, 22 kWh", p.price(Lab.at(9, 0), Lab.at(12, 0), 0, false, 22, 1.0, false, 0)));
        rows.add(quoteRow("reserved, 2 h", p.price(Lab.at(9, 0), Lab.at(11, 0), 0, false, 0, 1.0, true, 0)));
        return rows;
    }

    private static Map<String, Object> quoteRow(String stay, Quote q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stay", stay);
        m.put("minutes", q.minutes());
        m.put("totalMinor", q.totalMinor());
        List<String> lines = new ArrayList<>();
        for (QuoteLine l : q.lines()) {
            lines.add(l.rule() + ": " + l.text() + " = " + l.amountMinor());
        }
        m.put("lines", lines);
        return m;
    }

    private static List<String> ticketLife() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        List<String> out = new ArrayList<>();
        Response e = s.enter("s1", "E1", Vehicle.ev("EV42"), null, "e-1");
        String id = e.str("ticketId");
        out.add("09:00 entry " + e.status() + ": " + id + " in " + e.str("spot") + ", state " + e.str("state"));
        lab.advanceMinutes(150);
        Response q = s.quote(id, 18);
        out.add("11:30 quote: " + q.num("dueMinor") + " due (" + q.num("parkingMinor") + " parking + "
                + q.num("energyMinor") + " for 18 kWh)");
        Response pay = s.pay(id, 18, "ps-1");
        out.add("11:30 pay station " + pay.status() + ": " + pay.str("result") + ", charged " + pay.num("chargedMinor")
                + ", state " + s.ticket(id).state().name());
        lab.advanceMinutes(10);
        Response x = s.exit("s1", "X1", id, 18, "x-1");
        out.add("11:40 exit " + x.status() + ": " + x.str("result") + ", charged " + x.num("chargedMinor")
                + " (inside the 15 paid minutes), state " + s.ticket(id).state().name());
        Response again = s.exit("s1", "X1", id, 18, "x-2");
        out.add("11:41 exit with a new key " + again.status() + ": " + again.str("error"));
        return out;
    }

    private static List<String> lostTicket() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        List<String> out = new ArrayList<>();
        String id = s.enter("s1", "E1", Vehicle.car("LOST1"), null, "e-1").str("ticketId");
        lab.advanceMinutes(60);
        Response lost = s.reportLost(id);
        out.add("10:00 reported lost: state " + lost.str("state"));
        Response q = s.quote(id, 0);
        out.add("10:00 quote: " + q.num("dueMinor") + " due (lost-ticket minimum)");
        Response x = s.exit("s1", "X1", id, 0, "x-1");
        out.add("10:00 exit " + x.status() + ": " + x.str("result") + ", charged " + x.num("chargedMinor"));
        return out;
    }

    private static List<String> reservationLife() {
        ServiceConfig cfg = new ServiceConfig();
        Lab lab = new Lab(cfg, Lab.at(8, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        List<String> out = new ArrayList<>();
        Response r1 = s.reserve("s1", SpotType.EV, Lab.at(9, 0));
        Response r2 = s.reserve("s1", SpotType.EV, Lab.at(9, 0));
        String id1 = r1.str("reservationId");
        String id2 = r2.str("reservationId");
        out.add("08:00 booked " + id1 + " and " + id2 + " (EV, 09:00): " + r1.str("state"));
        lab.advanceMinutes(45);
        out.add("08:45 hold window opens: " + id1 + " " + st(s, id1) + ", " + id2 + " " + st(s, id2));
        lab.advanceMinutes(20);
        Response in = s.enter("s1", "E1", Vehicle.ev("RES1"), id1, "e-1");
        out.add("09:05 " + id1 + " checks in: ticket " + in.str("ticketId") + " in " + in.str("spot") + "; " + id1 + " "
                + st(s, id1));
        lab.advanceMinutes(11);
        out.add("09:16 " + id2 + " did not come (15 minutes grace): " + st(s, id2) + ", bay back on the boards");
        Response late = s.enter("s1", "E1", Vehicle.ev("RES2"), id2, "e-2");
        out.add("09:20 " + id2 + " arrives late: " + late.status() + " " + late.str("error"));
        int quota = (int) Math.floor(s.garage("s1").layout().capacity(SpotType.EV) * cfg.reservationQuota);
        out.add("quota: at most " + quota + " of " + s.garage("s1").layout().capacity(SpotType.EV)
                + " EV bays can be booked at once; walk-ins leave the last bays to bookings that start within "
                + (cfg.holdLeadMinutes + cfg.protectWindowMinutes) + " min");
        return out;
    }

    private static String st(ParkingService s, String reservationId) {
        Response r = s.reservation(reservationId);
        Object spot = r.body().get("spot");
        return r.str("state") + (spot == null ? "" : " in " + spot);
    }

    // ================================================================== 4. exit payments

    /** @return payment cases at the exit: retries, timeouts, duplicates, declines, pay stations */
    public static Map<String, Object> exitPayments() {
        List<Object> rows = new ArrayList<>();
        rows.add(payCase("normal exit after 2 h", false, (lab, id) -> {
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("provider charges, then times out; retry with the same key", false, (lab, id) -> {
            lab.scripted.next("after");
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("same, but each retry uses a fresh key (bug)", true, (lab, id) -> {
            lab.scripted.next("after");
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("timeout before charging, then ok", false, (lab, id) -> {
            lab.scripted.next("before");
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("answer lost, gate resends the same request", false, (lab, id) -> {
            exit(lab, id, "k1");
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("card declined, driver pays with another card", false, (lab, id) -> {
            lab.scripted.next("decline");
            Response d = exit(lab, id, "k1");
            if (d.status() != 402) {
                throw new IllegalStateException("expected a decline");
            }
            return exit(lab, id, "k2");
        }));
        rows.add(payCase("provider down for 3 attempts; gate retries later with the same key", false, (lab, id) -> {
            lab.scripted.next("down", "down", "down");
            Response r = exit(lab, id, "k1");
            if (r.status() != 503) {
                throw new IllegalStateException("expected 503");
            }
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("timeouts on all 3 attempts (outcome unknown), later retry", false, (lab, id) -> {
            lab.scripted.next("before", "before", "before");
            Response r = exit(lab, id, "k1");
            if (r.status() != 503) {
                throw new IllegalStateException("expected 503");
            }
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("same key reused for another ticket", false, (lab, id) -> {
            exit(lab, id, "k1");
            String other = lab.service.enter("s1", "E1", Vehicle.car("OTHER1"), null, "e-2").str("ticketId");
            return lab.service.exit("s1", "X1", other, 0, "k1");
        }));
        rows.add(payCase("paid at a pay station, exit 10 min later", false, (lab, id) -> {
            lab.service.pay(id, 0, "ps-1");
            lab.advanceMinutes(10);
            return exit(lab, id, "k1");
        }));
        rows.add(payCase("paid at a pay station, exit 40 min later", false, (lab, id) -> {
            lab.service.pay(id, 0, "ps-1");
            lab.advanceMinutes(40);
            return exit(lab, id, "k1");
        }));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("setup", "one car parked 2 h (700 due); provider faults scripted per call; 3 attempts, full-jitter "
                + "backoff; provider key = ticket id + payment number");
        m.put("cases", rows);
        return m;
    }

    private interface Case {
        Response run(Lab lab, String ticketId);
    }

    private static Response exit(Lab lab, String ticketId, String key) {
        return lab.service.exit("s1", "X1", ticketId, 0, key);
    }

    private static Map<String, Object> payCase(String name, boolean freshKey, Case c) {
        ServiceConfig cfg = new ServiceConfig();
        cfg.freshKeyPerRetry = freshKey;
        Lab lab = new Lab(cfg, Lab.at(9, 0), List.of(smallSite()));
        String id = lab.service.enter("s1", "E1", Vehicle.car("PAY123"), null, "e-1").str("ticketId");
        lab.advanceMinutes(120);
        Response r = c.run(lab, id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("case", name);
        m.put("status", r.status());
        m.put("answer", r.body().containsKey("error") ? r.str("error") : r.str("result"));
        m.put("replayed", r.replayed());
        m.put("chargedMinor", r.body().containsKey("chargedMinor") ? r.num("chargedMinor") : 0);
        m.put("providerCalls", lab.scripted.calls());
        m.put("chargesForTicket", lab.provider.chargesFor(id + ":pay-1") + lab.provider.chargesFor(id + ":pay-2"));
        m.put("customerChargedMinor", lab.provider.chargedMinor());
        m.put("ticketState", lab.service.ticket(id).state().name());
        return m;
    }

    // ================================================================== 5. multi-site and search

    /** @return partitioning by site id, rebalancing, a hot site, and search staleness */
    public static Map<String, Object> multiSiteSearch() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partitioning", partitioning());
        m.put("staleness", SearchStalenessSimulation.sweep(SEED));
        return m;
    }

    private static Map<String, Object> partitioning() {
        Rand r = new Rand(SEED);
        Map<String, Long> weights = new LinkedHashMap<>();
        for (int i = 1; i <= 500; i++) {
            double spots = r.lognormal(300, 0.6);
            double turnover = r.uniform(1, 4);
            weights.put(String.format("site-%04d", i), Math.round(spots * turnover * 2)); // gate ops per day
        }
        long total = weights.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sites", weights.size());
        m.put("gateOpsPerDay", total);
        List<Object> rows = new ArrayList<>();
        rows.add(balanceRow("hash ring, 8 vnodes", ringLoad(weights, 16, 8)));
        rows.add(balanceRow("hash ring, 64 vnodes", ringLoad(weights, 16, 64)));
        rows.add(balanceRow("hash mod 16", modLoad(weights, 16)));
        Map<String, Integer> packed = PartitionMap.weighted(weights, 16);
        long[] load = new long[16];
        weights.forEach((k, v) -> load[packed.get(k)] += v);
        rows.add(balanceRow("weighted placement", load));
        m.put("balance16Partitions", rows);
        // add a 17th partition
        PartitionMap ring = new PartitionMap(16, 64);
        Map<String, Integer> before = new LinkedHashMap<>();
        for (String s : weights.keySet()) {
            before.put(s, ring.partitionOf(s));
        }
        ring.addPartition();
        int movedRing = 0;
        int movedMod = 0;
        for (String s : weights.keySet()) {
            if (ring.partitionOf(s) != before.get(s)) {
                movedRing++;
            }
            if (Math.floorMod(PartitionMap.hash(s), 16) != Math.floorMod(PartitionMap.hash(s), 17)) {
                movedMod++;
            }
        }
        Map<String, Object> grow = new LinkedHashMap<>();
        grow.put("hashRingMovedPct", Math.round(movedRing * 1000.0 / weights.size()) / 10.0);
        grow.put("hashModMovedPct", Math.round(movedMod * 1000.0 / weights.size()) / 10.0);
        grow.put("idealPct", Math.round(1000.0 / 17) / 10.0);
        m.put("addSeventeenthPartition", grow);
        // a hot site: the airport does 100 times the median site's gate operations
        long median = weights.values().stream().sorted().toList().get(weights.size() / 2);
        long airportOps = median * 100;
        Map<String, Object> airport = new LinkedHashMap<>();
        airport.put("airportGateOpsPerDay", airportOps);
        Map<String, Long> withAirport = new LinkedHashMap<>(weights);
        withAirport.put("airport-p1", airportOps);
        long[] hotLoad = ringLoad(withAirport, 16, 64);
        airport.put("airportAloneOverMeanPartition", Math.round(airportOps * 100.0 / mean(hotLoad)) / 100.0);
        airport.put("ringMaxOverMean", maxOverMean(hotLoad));
        // split the site's key by floor group: 4 zones, each its own key on the ring
        Map<String, Long> split = new LinkedHashMap<>(weights);
        for (int z = 1; z <= 4; z++) {
            split.put("airport-p1#zone" + z, airportOps / 4);
        }
        airport.put("splitIntoFourZonesMaxOverMean", maxOverMean(ringLoad(split, 16, 64)));
        Map<String, Integer> packedHot = PartitionMap.weighted(split, 16);
        long[] packedLoad = new long[16];
        split.forEach((k, v) -> packedLoad[packedHot.get(k)] += v);
        airport.put("splitAndWeightedMaxOverMean", maxOverMean(packedLoad));
        m.put("hotSite", airport);
        return m;
    }

    private static long[] ringLoad(Map<String, Long> w, int partitions, int vnodes) {
        PartitionMap ring = new PartitionMap(partitions, vnodes);
        long[] load = new long[partitions];
        w.forEach((k, v) -> load[ring.partitionOf(k)] += v);
        return load;
    }

    private static long[] modLoad(Map<String, Long> w, int partitions) {
        long[] load = new long[partitions];
        w.forEach((k, v) -> load[(int) Math.floorMod(PartitionMap.hash(k), partitions)] += v);
        return load;
    }

    private static double mean(long[] load) {
        long sum = 0;
        for (long l : load) {
            sum += l;
        }
        return sum / (double) load.length;
    }

    private static double maxOverMean(long[] load) {
        long max = 0;
        for (long l : load) {
            max = Math.max(max, l);
        }
        return Math.round(max * 100.0 / mean(load)) / 100.0;
    }

    private static Map<String, Object> balanceRow(String name, long[] load) {
        long min = Long.MAX_VALUE;
        for (long l : load) {
            min = Math.min(min, l);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("placement", name);
        m.put("maxOverMean", maxOverMean(load));
        m.put("minOverMean", Math.round(min * 100.0 / mean(load)) / 100.0);
        return m;
    }

    // ================================================================== 6. failures

    /** @return an offline gate and its reconciliation, lying sensors, and a payment outage */
    public static Map<String, Object> failures() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("offlineGate", offlineGate());
        m.put("sensors", SensorSimulation.sweep(SEED));
        m.put("paymentOutage", ExitOutageSimulation.sweep(SEED));
        return m;
    }

    private static Map<String, Object> offlineGate() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(7, 0), List.of(smallSite()));
        ParkingService s = lab.service;
        List<String> timeline = new ArrayList<>();
        // two cars that came in earlier, online; one of them pays at the pay station
        String paid = s.enter("s1", "E2", Vehicle.car("EARLY1"), null, "a").str("ticketId");
        String unpaid = s.enter("s1", "E2", Vehicle.car("EARLY2"), null, "b").str("ticketId");
        lab.advanceMinutes(60);
        String token = s.pay(paid, 0, "ps-1").str("paidToken");
        long skew = 90_000; // the gate's clock runs 90 s fast
        Clock gateClock = () -> lab.clock.nowMillis() + skew;
        GateController gate = new GateController(s, "s1", "E1", gateClock, 3, s.paidTokens());
        gate.refreshLease();
        Garage g = s.garage("s1");
        timeline.add("08:00 gate E1 leases 3 bays for offline use (HELD lease:E1)");
        Response ackLost = gate.enterAckLost(Vehicle.car("OFF1"), "g-1");
        timeline.add("08:00 OFF1: the service issued a ticket but the answer was lost; the link drops; the gate "
                + "prints offline ticket " + ackLost.str("ticketId") + " for " + ackLost.str("spot"));
        Response o2 = gate.enter(Vehicle.car("OFF2"), "g-2");
        timeline.add("08:02 OFF2 offline: " + o2.str("ticketId") + " for " + o2.str("spot"));
        Response o3 = gate.enter(Vehicle.car("OFF3"), "g-3");
        timeline.add("08:03 OFF3 offline: " + o3.str("ticketId") + " for " + o3.str("spot"));
        // an attendant cancels the gate's lease at the service while it is offline; an online gate takes a bay
        int lastLeased = g.indexOf(o3.str("spot"));
        g.release(lastLeased, "lease:E1");
        Response online = s.enter("s1", "E2", Vehicle.car("ONLINE1"), null, "c");
        timeline.add("08:04 the lease on " + o3.str("spot") + " is cancelled at the service; gate E2 (online) "
                + "gives ONLINE1 " + online.str("spot"));
        Response o4 = gate.enter(Vehicle.car("OFF4"), "g-4");
        timeline.add("08:05 OFF4 offline, lease used up: " + o4.str("ticketId") + " for " + o4.str("spot"));
        Response o5 = gate.enter(Vehicle.car("EARLY2"), "g-5");
        timeline.add("08:06 EARLY2 again at E1 (a misread plate or a re-entry): " + o5.str("ticketId"));
        lab.advanceMinutes(6);
        timeline.add("08:06 exit offline " + paid + " with a paid token: " + gate.exitOffline(paid, token));
        timeline.add("08:06 exit offline " + unpaid + " without one: " + gate.exitOffline(unpaid, null));
        lab.advanceMinutes(20);
        List<Map<String, Object>> report = gate.reconnect(skew);
        timeline.add("08:26 link back; the gate uploads its journal; measured clock skew 90 s");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timeline", timeline);
        m.put("reconciliation", report);
        Map<String, Object> audit = s.audit();
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("doubleAssignedSpots", audit.get("doubleAssignedSpots"));
        // the ledger is right again, but a cancelled lease left one bay number on two printed tickets
        a.put("baysPrintedOnTwoTickets", report.stream()
                .filter(r -> "CONFLICT_REASSIGNED".equals(r.get("resolution"))).count());
        a.put("doubleCharges", audit.get("doubleCharges"));
        a.put("activeTickets", audit.get("activeTickets"));
        a.put("unpaidExitChargedMinor", s.ticket(unpaid).paidMinor());
        m.put("afterwards", a);
        return m;
    }

    // ================================================================== main

    /**
     * Prints every example.
     *
     * @param args optional example names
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
}
