package com.tutorials.parking.sim;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.Allocator;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.FloorLockAllocator;
import com.tutorials.parking.alloc.NaiveAllocator;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.PaymentProvider;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.payment.Sleeper;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import com.tutorials.parking.ticket.Ticket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The morning rush, on a virtual clock: 5 sites, 20 gates (3 entry lanes and 1 exit lane per
 * site), 06:30 to 09:30. Cars arrive with a peak around 08:00, overnight cars and short stays
 * leave, and every gate is a single-lane queue. Entries go through the real allocators and
 * strategies; exits go through the real {@link ParkingService#exit} with a payment provider that
 * is slow (median 250 ms) and sometimes times out, before or after charging.
 *
 * <p>Latency model (all lognormal): gate to service round trip median 40 ms, one database
 * operation median 1 ms. The naive design is a gate-side check-then-set: one round trip to
 * read a free spot, a second to write it, so two gates of a site can read the same free spot
 * in that window. Compare-and-set and per-floor locks run on the service, in one round trip.
 * A floor lock is a FIFO queue held for two database operations.
 *
 * <p>Same seed, same arrivals, same history: results are exact and go into a golden file.
 *
 * @author Animesh Kumar Dubey
 */
public final class RushSimulation {

    /** 06:30 on Monday 2 March 2026, UTC (the sites run on UTC to keep the examples simple). */
    public static final long EPOCH_MILLIS = 1_772_433_000_000L;

    /** Length of the simulated window. */
    public static final long WINDOW_MICROS = 3L * 3_600_000_000L;

    private static final long SECOND = 1_000_000L;
    private static final long BARRIER_MICROS = 4 * SECOND;
    private static final long RETRY_503_MICROS = 2 * SECOND;

    /**
     * One run's settings.
     *
     * @param name             label
     * @param allocator        {@code naive}, {@code floor-lock} or {@code cas}
     * @param strategy         allocation strategy name
     * @param freshKeyPerRetry the payment retry bug
     * @param demand           arrivals as a share of capacity
     * @param peakSdMinutes    spread of the arrival peak around 08:00 (smaller is a sharper rush)
     */
    public record Config(String name, String allocator, String strategy, boolean freshKeyPerRetry, double demand,
                         int peakSdMinutes) {
    }

    /** @return the configurations of the load test */
    public static List<Config> standardConfigs() {
        return List.of(
                new Config("naive, normal rush", "naive", "nearest", false, 0.95, 40),
                new Config("naive, event rush", "naive", "nearest", false, 0.95, 12),
                new Config("floor lock, event rush", "floor-lock", "nearest", false, 0.95, 12),
                new Config("cas nearest, event rush", "cas", "nearest", false, 0.95, 12),
                new Config("cas spread, event rush", "cas", "spread", false, 0.95, 12),
                new Config("cas, fresh retry key (bug)", "cas", "ev-first", true, 0.95, 40));
    }

    /** @return the five sites: 14 floors, 1,260 spots, 20 gates */
    public static List<SiteLayout> sites() {
        int[] floor = SiteLayout.standardFloor();
        GeoPoint c = new GeoPoint(52.0, 5.0);
        return List.of(
                SiteLayout.uniform("s1", "Central Station", c.offsetKm(0.2, 0.1), 4, floor).withGates(3, 1),
                SiteLayout.uniform("s2", "Riverside Mall", c.offsetKm(-1.5, 0.8), 3, floor).withGates(3, 1),
                SiteLayout.uniform("s3", "Tech Park", c.offsetKm(2.4, -1.9), 3, floor).withGates(3, 1),
                SiteLayout.uniform("s4", "Hospital", c.offsetKm(-0.6, -2.2), 2, floor).withGates(3, 1),
                SiteLayout.uniform("s5", "Stadium", c.offsetKm(3.1, 1.4), 2, floor).withGates(3, 1));
    }

    private record Car(String site, int gate, long arriveMicros, Vehicle vehicle, long stayMicros) {
    }

    /** A single-lane queue in front of a barrier. */
    private static final class Lane {
        final Deque<Runnable> waiting = new ArrayDeque<>();
        boolean busy;
    }

    private final Config cfg;
    private final long seed;
    private final VirtualClock clock = new VirtualClock(EPOCH_MILLIS);
    private final EventLoop loop = new EventLoop(clock);
    private final Rand lat;
    private final Sleeper.Virtual sleeper = new Sleeper.Virtual();
    private final ParkingService service;
    private final FakeProvider provider;
    private final Allocator allocator;
    private final Map<String, Lane> lanes = new LinkedHashMap<>();
    private final Map<String, long[]> floorFreeAt = new LinkedHashMap<>();

    private final Stats entryLat = new Stats();
    private final Stats exitLat = new Stats();
    private final Stats queueWait = new Stats();
    private final Stats lockWait = new Stats();
    private long attempted;
    private long admitted;
    private long turnedAway;
    private long casConflicts;
    private long exits;
    private long exit503;
    private long paymentTimeouts;
    private final long[] entriesPerMinute = new long[(int) (WINDOW_MICROS / (60 * SECOND)) + 600];

    /**
     * @param cfg  settings
     * @param seed random seed (arrivals and latencies)
     */
    public RushSimulation(Config cfg, long seed) {
        this.cfg = cfg;
        this.seed = seed;
        this.lat = new Rand(seed * 31 + 7);
        ServiceConfig sc = new ServiceConfig();
        sc.allocator = cfg.allocator();
        sc.strategy = cfg.strategy();
        sc.freshKeyPerRetry = cfg.freshKeyPerRetry();
        provider = new FakeProvider(new Rand(seed * 17 + 3), sleeper, 250_000, 2_000_000);
        provider.faults().timeoutAfterCharge = 0.02;
        provider.faults().timeoutBeforeCharge = 0.02;
        PaymentProvider counting = (key, intent, amount) -> {
            try {
                return provider.charge(key, intent, amount);
            } catch (PaymentProvider.ProviderTimeoutException e) {
                paymentTimeouts++;
                throw e;
            }
        };
        PaymentService payments = new PaymentService(counting, sleeper, new Rand(seed * 13 + 5), sc.paymentAttempts,
                sc.paymentBackoffMicros, sc.freshKeyPerRetry);
        service = new ParkingService(sc, clock, sites(), new EventBus(), provider, payments);
        allocator = service.allocator();
    }

    /**
     * Runs one configuration.
     *
     * @param cfg  settings
     * @param seed seed
     * @return the result row
     */
    public static Map<String, Object> run(Config cfg, long seed) {
        return new RushSimulation(cfg, seed).run();
    }

    private Map<String, Object> run() {
        Rand arrivals = new Rand(seed);
        int plate = 0;
        for (SiteLayout l : sites()) {
            Garage g = service.garage(l.id());
            floorFreeAt.put(l.id(), new long[l.floors()]);
            for (int i = 0; i < l.entryGates(); i++) {
                lanes.put(l.id() + "/E" + (i + 1), new Lane());
            }
            lanes.put(l.id() + "/X1", new Lane());
            // overnight cars, parked since the evening before; 80% leave during the morning
            int prefill = (int) Math.round(l.capacity() * 0.15);
            for (int i = 0; i < prefill; i++) {
                Vehicle v = vehicle(arrivals, ++plate);
                String id = service.tickets().newId(l.id());
                Allocation a = new CasAllocator(allocator.strategy()).allocate(g, v, id, SpotState.OCCUPIED);
                long entered = EPOCH_MILLIS - (long) (arrivals.uniform(7.5, 12.5) * 3_600_000L);
                Ticket t = service.openTicket(g, "E1", v, a.spot(), id, null, 0.0, entered);
                if (arrivals.chance(0.8)) {
                    long leave = (long) arrivals.uniform(0, 2 * 3_600) * SECOND;
                    loop.at(leave, () -> joinExit(l.id(), t));
                }
            }
            int n = (int) Math.round(l.capacity() * cfg.demand());
            for (int i = 0; i < n; i++) {
                long at;
                do {
                    at = (long) ((5_400 + arrivals.gaussian() * cfg.peakSdMinutes() * 60) * SECOND);
                } while (at < 0 || at >= WINDOW_MICROS);
                Vehicle v = vehicle(arrivals, ++plate);
                long stay = arrivals.chance(0.12) ? (long) (arrivals.lognormal(45, 0.5) * 60 * SECOND) : -1;
                Car car = new Car(l.id(), 1 + arrivals.nextInt(l.entryGates()), at, v, stay);
                loop.at(at, () -> join(lanes.get(car.site + "/E" + car.gate), () -> enter(car)));
            }
        }
        loop.run();
        return result();
    }

    private static Vehicle vehicle(Rand r, int n) {
        double d = r.next();
        String plate = "R" + String.format("%05d", n);
        if (d < 0.06) {
            return new Vehicle(plate, VehicleType.MOTORCYCLE, false, false, false);
        }
        if (d < 0.15) {
            return new Vehicle(plate, VehicleType.VAN, false, false, r.chance(0.05));
        }
        boolean ev = r.chance(0.12);
        return new Vehicle(plate, VehicleType.CAR, ev, ev && r.chance(0.6), r.chance(0.05));
    }

    // ------------------------------------------------------------------ lanes

    private void join(Lane lane, Runnable job) {
        long arrived = loop.now();
        Runnable timed = () -> {
            queueWait.add(loop.now() - arrived);
            job.run();
        };
        if (lane.busy) {
            lane.waiting.addLast(timed);
        } else {
            lane.busy = true;
            timed.run();
        }
    }

    /** The barrier closes behind the car; the next car in the lane moves up. */
    private void laneDone(Lane lane) {
        loop.after(BARRIER_MICROS, () -> {
            Runnable next = lane.waiting.pollFirst();
            if (next == null) {
                lane.busy = false;
            } else {
                next.run();
            }
        });
    }

    private long wan() {
        return (long) lat.lognormal(40_000, 0.5);
    }

    private long db() {
        return (long) lat.lognormal(1_000, 0.4);
    }

    // ------------------------------------------------------------------ entry

    private void enter(Car car) {
        attempted++;
        Garage g = service.garage(car.site);
        String gate = "E" + car.gate;
        String ticketId = service.tickets().newId(car.site);
        long t0 = loop.now();
        Lane lane = lanes.get(car.site + "/" + gate);
        long rtt = wan();
        Done done = spot -> {
            // the answer travels back to the gate
            loop.after(rtt / 2, () -> {
                entryLat.add(loop.now() - t0);
                if (spot < 0) {
                    turnedAway++;
                } else {
                    admitted++;
                    entriesPerMinute[(int) (loop.now() / (60 * SECOND))]++;
                    if (car.stayMicros > 0) {
                        Ticket t = service.ticket(ticketId);
                        loop.after(car.stayMicros, () -> joinExit(car.site, t));
                    }
                }
                laneDone(lane);
            });
        };
        loop.after(rtt / 2, () -> {
            switch (cfg.allocator()) {
                case "naive" -> naive(g, car, gate, ticketId, rtt, done);
                case "floor-lock" -> locked(g, car, gate, ticketId, 0, allocator.strategy().floorOrder(g, car.vehicle,
                        Allocator.salt(ticketId)), done);
                default -> cas(g, car, gate, ticketId, 0, done);
            }
        });
    }

    private interface Done {
        void spot(int spot);
    }

    /** Gate-side check-then-set: read in one round trip, write in a second one. */
    private void naive(Garage g, Car car, String gate, String ticketId, long rtt, Done done) {
        loop.after(db(), () -> {
            List<Allocator.Observed> plan = allocator.plan(g, car.vehicle, 1, Allocator.salt(ticketId));
            double occ = g.occupancy();
            if (plan.isEmpty()) {
                done.spot(-1);
                return;
            }
            long back = rtt / 2 + wan() / 2; // answer to the gate, then the write to the service
            loop.after(back + db(), () -> {
                Allocation a = ((NaiveAllocator) allocator).commit(g, plan, ticketId, SpotState.OCCUPIED);
                service.openTicket(g, gate, car.vehicle, a.spot(), ticketId, null, occ, clock.nowMillis());
                done.spot(a.spot());
            });
        });
    }

    /** Service-side compare-and-set: read candidates, CAS them, re-read on a lost race. */
    private void cas(Garage g, Car car, String gate, String ticketId, int round, Done done) {
        loop.after(db(), () -> {
            List<Allocator.Observed> plan = allocator.plan(g, car.vehicle, CasAllocator.CANDIDATES,
                    Allocator.salt(ticketId) + round);
            double occ = g.occupancy();
            if (plan.isEmpty() || round >= CasAllocator.MAX_ROUNDS) {
                done.spot(-1);
                return;
            }
            loop.after(db(), () -> {
                Allocation a = ((CasAllocator) allocator).commit(g, plan, ticketId, SpotState.OCCUPIED);
                casConflicts += a.conflicts();
                if (a.ok()) {
                    service.openTicket(g, gate, car.vehicle, a.spot(), ticketId, null, occ, clock.nowMillis());
                    done.spot(a.spot());
                } else {
                    cas(g, car, gate, ticketId, round + 1, done);
                }
            });
        });
    }

    /** Service-side per-floor lock: queue for the floor, search and claim while holding it. */
    private void locked(Garage g, Car car, String gate, String ticketId, int idx, List<Integer> floors, Done done) {
        if (idx >= floors.size()) {
            done.spot(-1);
            return;
        }
        int floor = floors.get(idx);
        long[] freeAt = floorFreeAt.get(g.id());
        long now = loop.now();
        long start = Math.max(now, freeAt[floor]);
        long hold = db() + db();
        freeAt[floor] = start + hold;
        lockWait.add(start - now);
        double occ = g.occupancy();
        loop.at(start + hold, () -> {
            Allocation a = ((FloorLockAllocator) allocator).tryFloor(g, car.vehicle, floor, ticketId,
                    SpotState.OCCUPIED);
            if (a.ok()) {
                service.openTicket(g, gate, car.vehicle, a.spot(), ticketId, null, occ, clock.nowMillis());
                done.spot(a.spot());
            } else {
                locked(g, car, gate, ticketId, idx + 1, floors, done);
            }
        });
    }

    // ------------------------------------------------------------------ exit

    private void joinExit(String site, Ticket t) {
        Lane lane = lanes.get(site + "/X1");
        join(lane, () -> exit(site, t, lane, "x-" + t.id(), loop.now()));
    }

    private void exit(String site, Ticket t, Lane lane, String key, long firstTry) {
        long rtt = wan();
        long t0 = loop.now();
        loop.after(rtt / 2, () -> {
            double hours = (clock.nowMillis() - t.entryMillis()) / 3_600_000.0;
            double kWh = t.vehicle().wantsCharging() ? Math.round(Math.min(40, hours * 7) * 10) / 10.0 : 0;
            sleeper.take();
            Response r = service.exit(site, "X1", t.id(), kWh, key);
            long spent = sleeper.take() + 3 * db();
            loop.after(spent + rtt / 2, () -> {
                exitLat.add(loop.now() - t0);
                if (r.status() == 503) {
                    exit503++;
                    loop.after(RETRY_503_MICROS, () -> exit(site, t, lane, key, firstTry));
                    return;
                }
                exits++;
                laneDone(lane);
            });
        });
    }

    // ------------------------------------------------------------------ result

    private Map<String, Object> result() {
        long doubleAssigned = 0;
        for (Garage g : service.garages().values()) {
            doubleAssigned += g.doubleAssignments();
        }
        long peak = 0;
        for (long n : entriesPerMinute) {
            peak = Math.max(peak, n);
        }
        long requests = attempted + exits + exit503;
        double seconds = WINDOW_MICROS / (double) SECOND;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", cfg.name());
        m.put("allocator", cfg.allocator());
        m.put("strategy", cfg.strategy());
        m.put("gates", lanes.size());
        m.put("entryRequests", attempted);
        m.put("admitted", admitted);
        m.put("turnedAwayFull", turnedAway);
        m.put("peakEntriesPerMinute", peak);
        m.put("throughputPerSecond", Math.round(requests / seconds * 1000) / 1000.0);
        m.put("errorRate", requests == 0 ? 0.0 : Math.round(exit503 * 10_000.0 / requests) / 10_000.0);
        m.put("doubleAssignedSpots", doubleAssigned);
        m.put("casConflicts", casConflicts);
        m.put("lockWaitP99Ms", lockWait.ms(0.99));
        m.put("entryP50Ms", entryLat.ms(0.50));
        m.put("entryP95Ms", entryLat.ms(0.95));
        m.put("entryP99Ms", entryLat.ms(0.99));
        m.put("laneQueueP95Ms", queueWait.ms(0.95));
        m.put("exits", exits);
        m.put("exitP50Ms", exitLat.ms(0.50));
        m.put("exitP95Ms", exitLat.ms(0.95));
        m.put("exitP99Ms", exitLat.ms(0.99));
        m.put("paymentTimeouts", paymentTimeouts);
        m.put("exitRetries503", exit503);
        m.put("doubleCharges", provider.doubleCharges());
        m.put("chargedMinor", provider.chargedMinor());
        return m;
    }
}
