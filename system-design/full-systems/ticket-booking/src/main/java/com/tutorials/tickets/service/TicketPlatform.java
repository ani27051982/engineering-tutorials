// Author: Animesh Kumar Dubey
package com.tutorials.tickets.service;

import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.flash.LoadShedder;
import com.tutorials.tickets.flash.RateLimiter;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.flash.WaitingRoom;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.metrics.Metrics;
import com.tutorials.tickets.metrics.Metrics.Sample;
import com.tutorials.tickets.routing.ShowRouter;
import com.tutorials.tickets.tickets.GateVerifier;
import com.tutorials.tickets.tickets.TicketSigner;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The running ticket platform behind the HTTP API: the demo catalogue, the hold service
 * partitioned by show over four hold nodes (the hot concert pinned to its own node), the
 * inventory database, the payment gateway (a fake that answers at once), the booking saga,
 * the ticket signer and gate scanners, a waiting room per hot show, a seat-map cache with
 * a change feed, a per-user rate limiter and a priority load shedder.
 *
 * <p>Time is the wall clock in microseconds since the platform started. One background
 * thread runs two jobs: every second it frees expired holds, finishes bookings and cancels that
 * stopped halfway and forgets idle rate-limit buckets; every 200 ms it ticks the waiting rooms.
 *
 * @author Animesh Kumar Dubey
 */
public final class TicketPlatform {

    /** Settings of the demo service. */
    public static final class Settings {
        /** Hold lifetime. */
        public long holdTtlMicros = 10 * 60 * 1_000_000L;
        /** Most seats one person may hold or own per show, and most seats in one hold. */
        public int maxSeatsPerUser = 6;
        /** A booking without a final state is finished by the background job after this. */
        public long recoverAfterMicros = 30_000_000;
        /** Seat-map snapshot lifetime. */
        public long seatMapTtlMicros = 1_000_000;
        /** Per-user bucket on holds and bookings: burst. */
        public double userBurst = 10;
        /** Per-user bucket: requests per second. */
        public double userRatePerSec = 5;
        /** In-flight requests at which even checkout is shed. */
        public int shedLimit = 64;
        /** Waiting room: admissions per second. */
        public double admitPerSec = 200;
        /** Waiting room: shoppers at once. */
        public int maxActive = 1_000;
        /** Waiting room: people in line at once. */
        public int maxWaiting = 1_000_000;
        /** Seed of the payment fake and the signing key. */
        public long seed = 18143;
    }

    /** Gate scanners per show; their ids come from the caller, so there must be an end. */
    private static final int MAX_GATES_PER_SHOW = 200;

    private final long t0 = System.nanoTime();
    private final Settings settings;
    private final Catalog catalog;
    private final ShowRouter router;
    private final InventoryDb db;
    private final HoldService holds;
    private final PaymentGateway gateway;
    private final TicketSigner signer;
    private final BookingService bookings;
    private final SeatMapCache seatMaps;
    private final RateLimiter userLimiter;
    private final LoadShedder shedder;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicLong rateLimited = new AtomicLong();
    private final Map<String, WaitingRoom> rooms = new TreeMap<>();
    private final Map<String, GateVerifier> gates = new ConcurrentHashMap<>();
    private final ScheduledExecutorService background = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "ticket-platform-background");
        t.setDaemon(true);
        return t;
    });

    /**
     * Builds the platform and starts its background threads.
     *
     * @param settings settings
     */
    public TicketPlatform(Settings settings) {
        this.settings = settings;
        catalog = Catalog.demo();
        router = new ShowRouter(64, List.of("hold-1", "hold-2", "hold-3", "hold-4"));
        for (Show s : catalog.shows()) {
            if (s.hot()) {
                router.pin(s.id(), 1, List.of("hold-hot-1"));
            }
        }
        db = InventoryDb.sync();
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = settings.holdTtlMicros;
        hc.maxSeatsPerUser = settings.maxSeatsPerUser;
        hc.maxSeatsPerHold = settings.maxSeatsPerUser;
        hc.firstVersion = System.currentTimeMillis();
        SecureRandom random = new SecureRandom();
        holds = new HoldService(catalog, router, db, hc, () -> {
            byte[] b = new byte[12];
            random.nextBytes(b);
            return "h_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        });
        gateway = new PaymentGateway(settings.seed);
        signer = new TicketSigner("k1", settings.seed);
        bookings = new BookingService(catalog, holds, gateway, signer, new BookingService.Config());
        seatMaps = new SeatMapCache(holds, settings.seatMapTtlMicros, 10_000);
        userLimiter = new RateLimiter(settings.userBurst, settings.userRatePerSec);
        shedder = new LoadShedder(LoadShedder.Policy.PRIORITY, settings.shedLimit);
        byte[] roomKey = new byte[32];
        random.nextBytes(roomKey);
        for (Show s : catalog.shows()) {
            if (s.hot()) {
                WaitingRoom.Config rc = new WaitingRoom.Config();
                rc.admitPerSec = settings.admitPerSec;
                rc.maxActive = settings.maxActive;
                rc.maxWaiting = settings.maxWaiting;
                rc.admissionTtlMicros = settings.holdTtlMicros;
                rooms.put(s.id(), new WaitingRoom(s.id(), rc, roomKey, nowMicros()));
            }
        }
        background.scheduleWithFixedDelay(this::everySecond, 1, 1, TimeUnit.SECONDS);
        background.scheduleWithFixedDelay(this::tickRooms, 200, 200, TimeUnit.MILLISECONDS);
    }

    /** @return microseconds since the platform started */
    public long nowMicros() {
        return (System.nanoTime() - t0) / 1_000;
    }

    private void everySecond() {
        List<Runnable> jobs = List.of(() -> holds.reapExpired(nowMicros()),
                () -> bookings.recover(settings.recoverAfterMicros, this::nowMicros),
                () -> userLimiter.evictIdle(nowMicros()));
        for (Runnable job : jobs) {
            try {
                job.run();
            } catch (RuntimeException e) {
                // keep the thread alive; the next pass retries
            }
        }
    }

    private void tickRooms() {
        try {
            for (WaitingRoom room : rooms.values()) {
                int[] c = counts(room.showId());
                room.tick(nowMicros(), c[0], c[1]);
            }
        } catch (RuntimeException e) {
            // keep ticking
        }
    }

    /**
     * @param showId show
     * @return free, held and sold seats right now
     */
    public int[] counts(String showId) {
        int[] c = new int[3];
        for (SeatStatus s : holds.snapshot(showId, nowMicros())) {
            c[s.ordinal()]++;
        }
        return c;
    }

    /** Stops the background threads. */
    public void stop() {
        background.shutdownNow();
    }

    /** @return the settings */
    public Settings settings() {
        return settings;
    }

    /** @return the catalogue */
    public Catalog catalog() {
        return catalog;
    }

    /** @return the router */
    public ShowRouter router() {
        return router;
    }

    /** @return the inventory database */
    public InventoryDb db() {
        return db;
    }

    /** @return the hold service */
    public HoldService holds() {
        return holds;
    }

    /** @return the payment fake */
    public PaymentGateway gateway() {
        return gateway;
    }

    /** @return the ticket signer */
    public TicketSigner signer() {
        return signer;
    }

    /** @return the booking saga */
    public BookingService bookings() {
        return bookings;
    }

    /** @return the seat-map cache and change feed */
    public SeatMapCache seatMaps() {
        return seatMaps;
    }

    /**
     * @param showId show
     * @return its waiting room, or null when the show has none
     */
    public WaitingRoom room(String showId) {
        return rooms.get(showId);
    }

    /**
     * @param userId account
     * @return true if the user may make another hold or booking request now
     */
    public boolean allowUser(String userId) {
        boolean ok = userLimiter.allow(userId, nowMicros());
        if (!ok) {
            rateLimited.incrementAndGet();
        }
        return ok;
    }

    /** @return accounts with a rate-limit bucket right now */
    public int limitedUsers() {
        return userLimiter.keys();
    }

    /** @return the load shedder */
    public LoadShedder shedder() {
        return shedder;
    }

    /** @return requests in flight, for the shedder */
    public AtomicInteger inFlight() {
        return inFlight;
    }

    /**
     * @param showId show
     * @param gateId gate
     * @return the gate's scanner (created on first use with the signer's public key)
     * @throws IllegalArgumentException when the show already has as many gates as it may have
     */
    public GateVerifier gate(String showId, String gateId) {
        if (!gates.containsKey(showId + "/" + gateId)
                && gates.keySet().stream().filter(k -> k.startsWith(showId + "/")).count() >= MAX_GATES_PER_SHOW) {
            throw new IllegalArgumentException("at most " + MAX_GATES_PER_SHOW + " gates per show");
        }
        return gates.computeIfAbsent(showId + "/" + gateId, k -> {
            // a gate device downloads the revocation list when it boots, then works offline
            GateVerifier g = new GateVerifier(gateId, showId, Map.of(signer.keyId(), signer.publicKey()));
            g.sync(bookings.revokedTickets(), List.of());
            return g;
        });
    }

    /**
     * What a sync of the gates found, by gate id.
     *
     * @param duplicates    tickets that were scanned at two gates while offline
     * @param revokedInside tickets that were admitted although they were cancelled
     */
    public record GateReport(Map<String, List<String>> duplicates, Map<String, List<String>> revokedInside) {
    }

    /**
     * Syncs every gate of a show: the bookings learn which tickets have been used (those can
     * no longer be cancelled), then each gate learns the revoked tickets and the other gates'
     * scans.
     *
     * @param showId show
     * @return what was found
     */
    public GateReport syncGates(String showId) {
        List<GateVerifier> mine = new ArrayList<>();
        for (Map.Entry<String, GateVerifier> e : new TreeMap<>(gates).entrySet()) {
            if (e.getKey().startsWith(showId + "/")) {
                mine.add(e.getValue());
            }
        }
        for (GateVerifier g : mine) {
            bookings.recordAdmissions(g.scanLog());
        }
        GateReport out = new GateReport(new LinkedHashMap<>(), new LinkedHashMap<>());
        for (GateVerifier g : mine) {
            List<String> others = new ArrayList<>();
            for (GateVerifier o : mine) {
                if (o != g) {
                    others.addAll(o.scanLog());
                }
            }
            out.duplicates().put(g.gateId(), g.sync(bookings.revokedTickets(), others));
            out.revokedInside().put(g.gateId(), g.admittedThenRevoked());
        }
        return out;
    }

    /**
     * Registers the platform's metrics.
     *
     * @param m registry
     */
    public void registerMetrics(Metrics m) {
        m.computed("tickets_holds_total", "counter", "Hold service events by kind", () -> {
            List<Sample> out = new ArrayList<>();
            holds.counters().forEach((k, v) -> out.add(sample(v, "event", k)));
            return out;
        });
        m.gauge("tickets_holds_live", "Holds not yet expired, released or confirmed",
                () -> holds.liveHolds(nowMicros()));
        m.gauge("tickets_hold_node_up", "Hold nodes up (1) or down (0)", () -> {
            List<Sample> out = new ArrayList<>();
            holds.nodesUp().forEach((k, v) -> out.add(sample(v, "node", k)));
            return out;
        });
        m.computed("tickets_bookings_total", "counter", "Booking saga events", () -> {
            List<Sample> out = new ArrayList<>();
            bookings.counters().forEach((k, v) -> out.add(sample(v, "event", k)));
            return out;
        });
        m.computed("tickets_payments_total", "counter", "Payment gateway calls by result", () -> {
            List<Sample> out = new ArrayList<>();
            gateway.counters().forEach((k, v) -> out.add(sample(v, "result", k)));
            return out;
        });
        m.gauge("tickets_seats_sold", "Seats sold in the inventory database", () -> db.soldTotal());
        m.gauge("tickets_seats_sold_twice", "Seats with two valid tickets (must be 0)",
                () -> bookings.audit().seatsSoldTwice());
        m.gauge("tickets_paid_without_tickets", "Bookings charged but without tickets (must be 0)", () -> {
            BookingService.Audit a = bookings.audit();
            return a.confirmedWithoutTickets() + a.paidNotConfirmed();
        });
        m.gauge("tickets_charged_twice", "Payments charged twice for one key (must be 0)",
                () -> bookings.audit().chargedTwice());
        m.gauge("tickets_seats_stuck", "Seats still sold to a refunded booking (must be 0)",
                () -> bookings.audit().seatsStuck());
        m.gauge("tickets_waiting_room", "Waiting room state per hot show", () -> {
            List<Sample> out = new ArrayList<>();
            rooms.forEach((show, room) -> room.counters().forEach((k, v) -> out.add(sample(v, "show", show,
                    "state", k))));
            return out;
        });
        m.computed("tickets_shed_total", "counter", "Requests shed by priority", () -> {
            List<Sample> out = new ArrayList<>();
            for (LoadShedder.Priority p : LoadShedder.Priority.values()) {
                out.add(sample(shedder.shed(p), "priority", p.name().toLowerCase()));
            }
            return out;
        });
        m.computed("tickets_rate_limited_total", "counter", "Hold and booking requests refused by the per-user limit",
                () -> List.of(sample(rateLimited.get())));
        m.computed("tickets_seat_map_total", "counter", "Seat-map cache reads by result", () -> List.of(
                sample(seatMaps.hits(), "result", "hit"), sample(seatMaps.rebuilds(), "result", "rebuild")));
        m.gauge("tickets_in_flight", "HTTP requests in flight", () -> inFlight.get());
    }

    private static Sample sample(double v, String... labels) {
        Map<String, String> l = new LinkedHashMap<>();
        for (int i = 0; i + 1 < labels.length; i += 2) {
            l.put(labels[i], labels[i + 1]);
        }
        return new Sample(l, v);
    }
}
