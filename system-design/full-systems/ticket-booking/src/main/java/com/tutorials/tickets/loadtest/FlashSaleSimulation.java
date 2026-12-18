// Author: Animesh Kumar Dubey
package com.tutorials.tickets.loadtest;

import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.BookingStatus;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.City;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.catalog.Venue;
import com.tutorials.tickets.core.Rand;
import com.tutorials.tickets.core.Scheduler;
import com.tutorials.tickets.core.Zipf;
import com.tutorials.tickets.flash.LoadShedder;
import com.tutorials.tickets.flash.LoadShedder.Priority;
import com.tutorials.tickets.flash.RateLimiter;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.flash.WaitingRoom;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.metrics.LatencyHistogram;
import com.tutorials.tickets.routing.ShowRouter;
import com.tutorials.tickets.tickets.TicketIssuer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.IntConsumer;

/**
 * The flash sale on a virtual clock: one million people and a few hundred bots go for
 * 50,000 seats the moment a concert goes on sale, and the real components (hold service,
 * seat-map cache, waiting room, rate limiter, load shedder, booking saga with payments)
 * handle them. Every configuration sees the same people arriving at the same times.
 *
 * <p>The model:
 * <ul>
 *   <li>Arrivals: 60% of people are on the page at the on-sale and arrive within seconds
 *       (log-normal, median 3 s), the rest over the next minutes (exponential, mean 60 s).
 *       Each wants 1 to 4 seats. Bots arrive in the first 200 ms, act in 50 ms and retry
 *       every 100 ms; 20 bot accounts share each IP address.</li>
 *   <li>The web tier is a pool of workers with a queue in front and a {@link LoadShedder};
 *       a request that waited past its client's deadline is dropped when it reaches a
 *       worker. Seat maps cost 2 ms, holds 1 ms, checkouts 2 ms.</li>
 *   <li>A person loads the seat map, thinks (median 6 s), and asks to hold seats that
 *       looked free; a refused hold sends them back to the map; four failed requests
 *       (shed or timed out) and they give up, six refused holds too. With a hold they pay
 *       (median 40 s); 5% abandon and their hold expires after 10 minutes; 3% of cards
 *       are declined.</li>
 *   <li>With the waiting room, people join a line on the edge (no web-tier cost), are let
 *       in by the room, notice within 5 s (they poll), and only then load the map.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class FlashSaleSimulation {

    /** The show on sale. */
    public static final String SHOW = "shw-flash";

    /** Workload and capacity. */
    public static final class Workload {
        /** People. */
        public int humans = 1_000_000;
        /** Bot accounts. */
        public int bots = 500;
        /** IP addresses the bots share. */
        public int botIps = 25;
        /** Arena sections. */
        public int sections = 100;
        /** Rows per section. */
        public int rowsPerSection = 20;
        /** Seats per row. */
        public int seatsPerRow = 25;
        /** Section popularity skew. */
        public double sectionZipf = 0.8;
        /** Share of people already waiting at the on-sale. */
        public double earlyShare = 0.6;
        /** Their reaction time, median seconds (log-normal, sigma 0.8). */
        public double earlyMedianSec = 3;
        /** The others arrive over this mean (exponential), seconds. */
        public double lateMeanSec = 60;
        /** Web-tier workers. */
        public int workers = 40;
        /** Seat map request cost. */
        public long browseServiceMicros = 2_000;
        /** Hold request cost. */
        public long holdServiceMicros = 1_000;
        /** Checkout request cost. */
        public long checkoutServiceMicros = 2_000;
        /** Load (queued plus in service) at which even checkout is shed. */
        public int shedLimit = 20_000;
        /** A seat-map request is abandoned by its client after this. */
        public long browseDeadlineMicros = 3_000_000;
        /** A hold or checkout request is abandoned after this. */
        public long checkoutDeadlineMicros = 5_000_000;
        /** Time to pick seats, median seconds (log-normal, sigma 0.5). */
        public double thinkMedianSec = 6;
        /** Time to pick again after a refusal, median seconds. */
        public double rethinkMedianSec = 2;
        /** Time to pay, median seconds (log-normal, sigma 0.5). */
        public double payMedianSec = 40;
        /** Share of holders who never pay. */
        public double abandonRate = 0.05;
        /** Share of cards declined. */
        public double declineRate = 0.03;
        /** Share of payment requests that time out (retried with the same key). */
        public double paymentTimeoutRate = 0.005;
        /** Hold lifetime. */
        public long holdTtlMicros = 10 * 60 * 1_000_000L;
        /** Seat-map snapshot TTL. */
        public long viewTtlMicros = 5_000_000;
        /** Delay of a pushed seat change. */
        public long pushDelayMicros = 300_000;
        /** Waiting room: admissions per second. */
        public double admitPerSec = 2_000;
        /** Waiting room: people choosing seats at once. */
        public int maxActive = 10_000;
        /** Waiting room: people poll their status this often. */
        public long pollMicros = 5_000_000;
        /** Refused holds before a person gives up. */
        public int maxHoldTries = 6;
        /** Failed requests (shed, timed out, rate limited) before a person gives up. */
        public int maxFailures = 4;
        /** Seats a bot asks for without limits. */
        public int botSeats = 8;
        /** Bookings a bot tries to make. */
        public int botBookings = 4;
        /** Failed requests after which a bot stops (a minute of retrying). */
        public int botMaxFailures = 600;
        /** Bot retry interval. */
        public long botRetryMicros = 100_000;
        /** Seats per account with limits on. */
        public int seatCap = 4;
        /** Per-IP bucket: burst. */
        public double ipBurst = 10;
        /** Per-IP bucket: requests per second. */
        public double ipRate = 2;
        /** End of the simulation. */
        public long maxTimeMicros = 20 * 60 * 1_000_000L;
        /** Seed. */
        public long seed = 2027;

        /** @return the standard workload */
        public static Workload standard() {
            return new Workload();
        }
    }

    /**
     * One configuration: each row of the table adds one protection to the row above.
     *
     * @param name        row name
     * @param waitingRoom people queue on the edge and are let in by the room
     * @param policy      load shedding policy
     * @param limits      per-account seat cap and per-IP rate limit
     * @param deltas      seat-map changes are pushed (otherwise a snapshot with a TTL)
     */
    public record Config(String name, boolean waitingRoom, LoadShedder.Policy policy, boolean limits,
                         boolean deltas) {
    }

    /** @return the five rows of the table */
    public static List<Config> configs() {
        return List.of(
                new Config("free-for-all", false, LoadShedder.Policy.FIFO, false, false),
                new Config("+ priority shedding", false, LoadShedder.Policy.PRIORITY, false, false),
                new Config("+ per-account limits", false, LoadShedder.Policy.PRIORITY, true, false),
                new Config("+ waiting room", true, LoadShedder.Policy.PRIORITY, true, false),
                new Config("+ pushed seat deltas", true, LoadShedder.Policy.PRIORITY, true, true));
    }

    /**
     * One row of results.
     *
     * @param config            row name
     * @param seatsSold         seats sold (of 50,000)
     * @param sold90Sec         seconds until 90% of the seats had sold, or -1 if they never did
     * @param soldAt            seats sold by each of {@link #MARKS_SEC}
     * @param peakSeatsPerSec   most seats sold in one second
     * @param avgSeatsPerSec    seats sold per second until 90% had sold
     * @param orderKeptPct      first-come order kept (100 = nobody overtaken by someone who came 5 s later)
     * @param humansWithSeats   people who got seats
     * @param botSeatPct        share of the seats sold that went to bots
     * @param holdAttempts      hold requests that reached the hold service
     * @param staleRefusals     holds refused because a seat shown free was gone
     * @param staleUsers        people who were shown at least one seat as free that was gone
     * @param staleRefusalPct   share of hold attempts refused that way
     * @param checkoutP50Ms     hold and checkout requests: median latency
     * @param checkoutP95Ms     95th percentile
     * @param checkoutP99Ms     99th percentile
     * @param browseShed        seat-map requests shed
     * @param checkoutShed      hold and checkout requests shed
     * @param timedOut          requests dropped after their client gave up
     * @param rateLimited       requests refused by a rate limit
     * @param gaveUp            people who gave up after failures
     * @param soldOutTold       people told it was sold out (waiting room)
     * @param peakRequestsPerSec most requests offered to the web tier in one second
     * @param seatsSoldTwice    seats with two tickets (must be 0)
     * @param paidWithoutTickets bookings that were charged but have no tickets (must be 0)
     */
    public record Result(String config, int seatsSold, double sold90Sec, List<Integer> soldAt, int peakSeatsPerSec,
                         double avgSeatsPerSec, double orderKeptPct, int humansWithSeats, double botSeatPct,
                         long holdAttempts, long staleRefusals, long staleUsers, double staleRefusalPct,
                         double checkoutP50Ms, double checkoutP95Ms, double checkoutP99Ms, long browseShed,
                         long checkoutShed, long timedOut, long rateLimited, long gaveUp, long soldOutTold,
                         long peakRequestsPerSec, int seatsSoldTwice, int paidWithoutTickets) {
    }

    /** Points on the timeline of seats sold, seconds after the on-sale. */
    public static final List<Integer> MARKS_SEC = List.of(10, 30, 60, 120, 300, 600, 900);

    // ------------------------------------------------------------------------------------

    private static final byte NEW = 0;
    private static final byte WAITING = 1;
    private static final byte SHOPPING = 2;
    private static final byte HOLDING = 3;
    private static final byte BOUGHT = 4;
    private static final byte GAVE_UP = 5;
    private static final byte ABANDONED = 6;

    private final Workload w;
    private final Config cfg;
    private final Scheduler s = new Scheduler();
    private final SplittableRandom rnd;
    private final Screen screen;
    private final HoldService holds;
    private final BookingService bookings;
    private final SeatMapCache maps;
    private final LoadShedder shedder;
    private final RateLimiter ipLimiter;
    private final WaitingRoom room;
    private final Zipf sectionPick;
    private final int[][] nearestCentre;
    private final int n;
    private final long[] arrival;
    private final byte[] state;
    private final byte[] wanted;
    private final short[] holdTries;
    private final short[] failures;
    private final byte[] booked;
    private final boolean[] sawStale;
    private final int[] seatsOf;
    private final View[] userView;
    private final int[] joinOrder;
    private int joined;
    private int admittedSoFar;
    // mirror of the truth, kept from the hold service's change feed
    private int free;
    private int heldCount;
    private int soldCount;
    private final int[] soldPerSec;
    private final SeatStatus[] mirror;
    private final View live;
    private final Map<SeatMapCache.Snapshot, View> snapshotViews = new IdentityHashMap<>();
    // web tier
    private int busy;
    private int queued;
    private final List<Deque<Req>> queues = new ArrayList<>();
    private final LatencyHistogram checkoutLatency = new LatencyHistogram(1 << 20);
    private final long[] offeredPerSec;
    private long timedOut;
    private long rateLimited;
    private long holdAttempts;
    private long staleRefusals;
    private long gaveUp;

    private static final class View {
        final boolean[] free;
        final int[] rowFree;

        View(boolean[] free, int[] rowFree) {
            this.free = free;
            this.rowFree = rowFree;
        }
    }

    private record Req(int user, Priority p, long service, long arrived, long deadline, Runnable ok, Runnable fail) {
    }

    private FlashSaleSimulation(Workload w, Config cfg) {
        this.w = w;
        this.cfg = cfg;
        this.rnd = new SplittableRandom(w.seed ^ 0x5DEECE66DL);
        Catalog catalog = new Catalog();
        catalog.add(new City("MUM", "Mumbai", "west"));
        catalog.add(new Venue("ven-flash", "MUM", "Stadium"));
        screen = Catalog.arena("ven-flash-arena", "ven-flash", w.sections, w.rowsPerSection, w.seatsPerRow);
        catalog.add(screen);
        catalog.add(new Show(SHOW, "evt-flash", "Flash sale", "MUM", "ven-flash", screen.id(), Catalog.DAY0, true));
        ShowRouter router = new ShowRouter(64, List.of("hold-1", "hold-2", "hold-3", "hold-4"));
        router.pin(SHOW, 1, List.of("hold-hot-1"));
        HoldService.Config hc = new HoldService.Config();
        hc.ttlMicros = w.holdTtlMicros;
        hc.orphanRule = false;
        hc.maxSeatsPerHold = Math.max(w.botSeats, 4);
        hc.maxSeatsPerUser = cfg.limits() ? w.seatCap : 0;
        holds = HoldService.withCounterTokens(catalog, router, InventoryDb.sync(), hc);
        PaymentGateway gw = new PaymentGateway(w.seed);
        gw.declineRate = w.declineRate;
        gw.timeoutRate = w.paymentTimeoutRate;
        bookings = new BookingService(catalog, holds, gw, TicketIssuer.unsigned(), new BookingService.Config());
        maps = new SeatMapCache(holds, w.viewTtlMicros, 1);
        shedder = new LoadShedder(cfg.policy(), w.shedLimit);
        ipLimiter = new RateLimiter(w.ipBurst, w.ipRate);
        room = cfg.waitingRoom() ? new WaitingRoom(SHOW, roomConfig(), "flash-key".getBytes(StandardCharsets.UTF_8), 0)
                : null;
        sectionPick = new Zipf(w.sections, w.sectionZipf);
        // for each run length, the run starts in a row from the middle outwards
        nearestCentre = new int[w.seatsPerRow + 1][];
        for (int k = 1; k <= w.seatsPerRow; k++) {
            double centre = (w.seatsPerRow - k) / 2.0;
            Integer[] o = new Integer[w.seatsPerRow - k + 1];
            for (int p = 0; p < o.length; p++) {
                o[p] = p;
            }
            Arrays.sort(o, (a, b) -> Double.compare(Math.abs(a - centre), Math.abs(b - centre)));
            nearestCentre[k] = Arrays.stream(o).mapToInt(Integer::intValue).toArray();
        }
        for (int i = 0; i < 3; i++) {
            queues.add(new ArrayDeque<>());
        }
        n = w.humans + w.bots;
        if (n >= 1 << 21) {
            throw new IllegalArgumentException("at most 2,097,151 people and bots");
        }
        arrival = new long[n];
        state = new byte[n];
        wanted = new byte[n];
        holdTries = new short[n];
        failures = new short[n];
        booked = new byte[n];
        sawStale = new boolean[n];
        seatsOf = new int[n];
        userView = cfg.deltas() ? null : new View[n];
        joinOrder = cfg.waitingRoom() ? new int[n] : null;
        free = screen.capacity();
        mirror = new SeatStatus[screen.capacity()];
        Arrays.fill(mirror, SeatStatus.FREE);
        soldPerSec = new int[(int) (w.maxTimeMicros / 1_000_000) + 2];
        offeredPerSec = new long[soldPerSec.length];
        boolean[] all = new boolean[screen.capacity()];
        Arrays.fill(all, true);
        int[] rows = new int[screen.rows().size()];
        Arrays.fill(rows, w.seatsPerRow);
        live = new View(all, rows);
        holds.addListener((show, seat, status, version, now) -> onSeatChange(seat, status, now));
    }

    private WaitingRoom.Config roomConfig() {
        WaitingRoom.Config c = new WaitingRoom.Config();
        c.admitPerSec = w.admitPerSec;
        c.maxActive = w.maxActive;
        c.admissionTtlMicros = w.holdTtlMicros;
        c.seatsPerShopper = 2.5;
        return c;
    }

    /**
     * Runs every configuration.
     *
     * @param w the workload
     * @return one result per configuration
     */
    public static List<Result> runAll(Workload w) {
        List<Result> out = new ArrayList<>();
        for (Config c : configs()) {
            out.add(run(w, c));
        }
        return out;
    }

    /**
     * @param w   the workload
     * @param cfg one configuration
     * @return its numbers
     */
    public static Result run(Workload w, Config cfg) {
        return new FlashSaleSimulation(w, cfg).go();
    }

    // ---- the truth and the views ---------------------------------------------------------

    private void onSeatChange(int seat, SeatStatus status, long now) {
        // keep counts of free, held and sold
        SeatStatus before = mirror[seat];
        mirror[seat] = status;
        count(before, -1);
        count(status, 1);
        if (status == SeatStatus.SOLD) {
            soldPerSec[(int) Math.min(soldPerSec.length - 1, now / 1_000_000)]++;
        }
        if (cfg.deltas()) {
            boolean f = status == SeatStatus.FREE;
            s.schedule(w.pushDelayMicros, () -> {
                if (live.free[seat] != f) {
                    live.free[seat] = f;
                    live.rowFree[screen.seats().get(seat).row()] += f ? 1 : -1;
                }
            });
        }
    }


    private void count(SeatStatus st, int d) {
        switch (st) {
            case FREE -> free += d;
            case HELD -> heldCount += d;
            default -> soldCount += d;
        }
    }

    private View snapshotView(long now) {
        SeatMapCache.Snapshot snap = maps.snapshot(SHOW, now);
        return snapshotViews.computeIfAbsent(snap, k -> {
            snapshotViews.clear();
            boolean[] f = new boolean[k.status().length];
            int[] rows = new int[screen.rows().size()];
            for (int i = 0; i < f.length; i++) {
                f[i] = k.status()[i] == SeatStatus.FREE;
                if (f[i]) {
                    rows[screen.seats().get(i).row()]++;
                }
            }
            return new View(f, rows);
        });
    }

    /** Seats that look free in the view: one of the three runs nearest the middle of a row. */
    private List<String> choose(View v, int k) {
        int section = sectionPick.next(rnd);
        int startRow = (int) Math.min(w.rowsPerSection - 1, Math.floor(-StrictMath.log(1 - rnd.nextDouble()) * 4));
        int[] starts = new int[3];
        for (int sec = section; sec < section + w.sections; sec++) {
            int sc = sec % w.sections;
            for (int dr = 0; dr < w.rowsPerSection; dr++) {
                int row = sc * w.rowsPerSection + (startRow + dr) % w.rowsPerSection;
                if (v.rowFree[row] < k) {
                    continue;
                }
                int first = screen.blockStart(row, 0);
                int found = 0;
                for (int p : nearestCentre[k]) {
                    boolean ok = true;
                    for (int j = 0; j < k && ok; j++) {
                        ok = v.free[first + p + j];
                    }
                    if (ok) {
                        starts[found++] = p;
                        if (found == 3) {
                            break;
                        }
                    }
                }
                if (found == 0) {
                    continue;
                }
                int st = starts[rnd.nextInt(found)];
                List<String> ids = new ArrayList<>(k);
                for (int j = 0; j < k; j++) {
                    ids.add(screen.seats().get(first + st + j).id());
                }
                return ids;
            }
        }
        return null;
    }

    // ---- the web tier -------------------------------------------------------------------

    private void request(int user, Priority p, long service, long deadline, Runnable ok, Runnable fail) {
        long now = s.now();
        offeredPerSec[(int) Math.min(offeredPerSec.length - 1, now / 1_000_000)]++;
        // A person on their own address never trips a burst of 10 at human pace, so only the
        // bots' shared addresses are checked; it keeps a million buckets out of the run.
        if (cfg.limits() && bot(user) && !ipLimiter.allow(ip(user), now)) {
            rateLimited++;
            fail.run();
            return;
        }
        if (!shedder.admit(p, queued + busy)) {
            fail.run();
            return;
        }
        Req r = new Req(user, p, service, now, now + deadline, ok, fail);
        if (busy < w.workers) {
            start(r);
        } else {
            queues.get(cfg.policy() == LoadShedder.Policy.PRIORITY ? p.ordinal() : 0).addLast(r);
            queued++;
        }
    }

    private void start(Req r) {
        busy++;
        s.schedule(r.service, () -> {
            busy--;
            if (r.p == Priority.CHECKOUT) {
                checkoutLatency.record(s.now() - r.arrived);
            }
            r.ok.run();
            next();
        });
    }

    private void next() {
        while (busy < w.workers && queued > 0) {
            Req r = null;
            for (Deque<Req> q : queues) {
                if (!q.isEmpty()) {
                    r = q.pollFirst();
                    break;
                }
            }
            queued--;
            if (s.now() > r.deadline) {
                timedOut++;
                r.fail.run();
                continue;
            }
            start(r);
        }
    }

    private String ip(int user) {
        return user >= w.humans ? "ip-bot-" + ((user - w.humans) % w.botIps) : "ip-" + user;
    }

    private String id(int user) {
        return (user >= w.humans ? "bot" : "u") + user;
    }

    private boolean bot(int user) {
        return user >= w.humans;
    }

    private long logNormal(double medianSec, double sigma) {
        return Rand.logNormalMicros(rnd, medianSec, sigma);
    }

    // ---- people ----------------------------------------------------------------------------

    private Result go() {
        SplittableRandom arrivals = new SplittableRandom(w.seed);
        for (int u = 0; u < w.humans; u++) {
            double sec = arrivals.nextDouble() < w.earlyShare
                    ? w.earlyMedianSec * StrictMath.exp(0.8 * Rand.gaussian(arrivals))
                    : -StrictMath.log(1 - arrivals.nextDouble()) * w.lateMeanSec;
            arrival[u] = Math.round(Math.min(sec, 600) * 1e6);
            double k = arrivals.nextDouble();
            wanted[u] = (byte) (k < 0.20 ? 1 : k < 0.65 ? 2 : k < 0.80 ? 3 : 4);
        }
        for (int b = 0; b < w.bots; b++) {
            int u = w.humans + b;
            arrival[u] = Math.round(arrivals.nextDouble() * 200_000);
            wanted[u] = (byte) (cfg.limits() ? w.seatCap : w.botSeats);
        }
        // arrivals are fed one at a time in time order, so the event queue stays small
        long[] order = new long[n];
        for (int u = 0; u < n; u++) {
            order[u] = (arrival[u] << 21) | u;
        }
        Arrays.sort(order);
        feed(order, 0);
        if (room != null) {
            tickRoom();
        }
        tickReaper();
        while (s.nextTime() <= w.maxTimeMicros && s.runNext()) {
            // run
        }
        return result();
    }

    private void feed(long[] order, int i) {
        if (i >= order.length) {
            return;
        }
        s.at(order[i] >>> 21, () -> {
            int j = i;
            long at = order[i] >>> 21;
            while (j < order.length && (order[j] >>> 21) == at) {
                arrive((int) (order[j] & ((1 << 21) - 1)));
                j++;
            }
            feed(order, j);
        });
    }

    private void tickRoom() {
        s.schedule(200_000, () -> {
            int admitted = room.tick(s.now(), free, heldCount);
            for (int i = 0; i < admitted; i++) {
                int u = joinOrder[admittedSoFar++];
                long notice = bot(u) ? 50_000 : Math.round(rnd.nextDouble() * w.pollMicros);
                s.schedule(notice, () -> {
                    state[u] = SHOPPING;
                    browse(u);
                });
            }
            if (!room.soldOut()) {
                tickRoom();
            }
        });
    }

    private void tickReaper() {
        s.schedule(5_000_000, () -> {
            holds.reapExpired(s.now());
            if (s.now() < w.maxTimeMicros) {
                tickReaper();
            }
        });
    }

    private void arrive(int u) {
        if (room != null) {
            room.join(id(u), s.now());
            joinOrder[joined++] = u;
            state[u] = WAITING;
            return;
        }
        state[u] = SHOPPING;
        browse(u);
    }

    private void browse(int u) {
        request(u, Priority.BROWSE, w.browseServiceMicros, w.browseDeadlineMicros, () -> {
            if (!cfg.deltas()) {
                userView[u] = snapshotView(s.now());
            }
            long think = bot(u) ? 50_000 : logNormal(holdTries[u] == 0 ? w.thinkMedianSec : w.rethinkMedianSec, 0.5);
            s.schedule(think, () -> tryHold(u));
        }, () -> failed(u, this::browse));
    }

    private void tryHold(int u) {
        View v = cfg.deltas() ? live : userView[u];
        List<String> seats = choose(v, wanted[u]);
        if (seats == null) {
            giveUp(u); // the map shows nothing left
            return;
        }
        request(u, Priority.CHECKOUT, w.holdServiceMicros, w.checkoutDeadlineMicros, () -> {
            long now = s.now();
            if (room != null && !room.verify(roomToken(u), id(u), now)) {
                giveUp(u);
                return;
            }
            holdAttempts++;
            HoldService.HoldResult r = holds.hold(SHOW, seats, id(u), now);
            switch (r.outcome()) {
                case HELD -> onHeld(u, r, seats.size());
                case TAKEN -> {
                    staleRefusals++;
                    sawStale[u] = true;
                    holdTries[u]++;
                    if (!bot(u) && holdTries[u] >= w.maxHoldTries) {
                        giveUp(u);
                    } else if (bot(u)) {
                        s.schedule(w.botRetryMicros, () -> browse(u));
                    } else if (cfg.deltas()) {
                        s.schedule(logNormal(w.rethinkMedianSec, 0.5), () -> tryHold(u));
                    } else {
                        s.schedule(1_000_000, () -> browse(u));
                    }
                }
                default -> giveUp(u); // the per-account cap
            }
        }, () -> failed(u, this::tryHold));
    }

    private String roomToken(int u) {
        return room.status(id(u), s.now()).token();
    }

    private void onHeld(int u, HoldService.HoldResult r, int k) {
        state[u] = HOLDING;
        if (room != null) {
            room.finish(id(u));
        }
        if (!bot(u) && rnd.nextDouble() < w.abandonRate) {
            state[u] = ABANDONED;
            return; // the hold expires after its TTL
        }
        long pay = bot(u) ? 2_000_000 : logNormal(w.payMedianSec, 0.5);
        s.schedule(pay, () -> checkout(u, r.token(), k));
    }

    private void checkout(int u, String token, int k) {
        request(u, Priority.CHECKOUT, w.checkoutServiceMicros, w.checkoutDeadlineMicros, () -> {
            long now = s.now();
            Booking b;
            try {
                b = bookings.start(id(u), SHOW, token, "chk-" + u + "-" + booked[u], now).booking();
            } catch (BookingService.CheckoutException e) {
                giveUp(u); // the hold expired while they were paying
                return;
            }
            bookings.runToEnd(b, s::now);
            if (b.status() == BookingStatus.CONFIRMED) {
                booked[u]++;
                seatsOf[u] += k;
                state[u] = BOUGHT;
                if (bot(u) && booked[u] < w.botBookings) {
                    state[u] = SHOPPING;
                    s.schedule(w.botRetryMicros, () -> browse(u));
                }
            } else {
                giveUp(u);
            }
        }, () -> failed(u, x -> checkout(x, token, k)));
    }

    private void failed(int u, IntConsumer retry) {
        failures[u]++;
        if (bot(u)) {
            if (failures[u] < w.botMaxFailures) {
                s.schedule(w.botRetryMicros, () -> retry.accept(u));
            }
            return;
        }
        if (failures[u] >= w.maxFailures) {
            giveUp(u);
            return;
        }
        s.schedule(2_000_000 + Math.round(rnd.nextDouble() * 3_000_000), () -> retry.accept(u));
    }

    private void giveUp(int u) {
        if (state[u] != BOUGHT && state[u] != GAVE_UP) {
            state[u] = seatsOf[u] > 0 ? BOUGHT : GAVE_UP;
            if (seatsOf[u] == 0) {
                gaveUp++;
            }
        }
        if (room != null) {
            room.finish(id(u));
        }
    }

    // ---- results -------------------------------------------------------------------------

    private Result result() {
        int sold = holds.db().soldCount(SHOW);
        int botSeats = 0;
        int humansWithSeats = 0;
        long staleUsers = 0;
        long soldOutTold = 0;
        List<Long> winners = new ArrayList<>();
        long[] losers = new long[w.humans];
        int nl = 0;
        for (int u = 0; u < n; u++) {
            if (sawStale[u] && !bot(u)) {
                staleUsers++;
            }
            if (bot(u)) {
                botSeats += seatsOf[u];
                continue;
            }
            if (seatsOf[u] > 0) {
                humansWithSeats++;
                winners.add(arrival[u]);
            } else if (state[u] != ABANDONED) {
                losers[nl++] = arrival[u];
                if (state[u] == WAITING) {
                    soldOutTold++;
                }
            }
        }
        long[] l = Arrays.copyOf(losers, nl);
        Arrays.sort(l);
        long unfair = 0;
        long fair = 0;
        for (long a : winners) {
            unfair += lowerBound(l, a - 5_000_000);
            fair += nl - lowerBound(l, a + 5_000_000 + 1);
        }
        double orderKept = unfair + fair == 0 ? 100 : 100.0 * fair / (unfair + fair);
        int cumulative = 0;
        double sold90 = -1;
        int peak = 0;
        int target = (int) Math.ceil(0.9 * screen.capacity());
        List<Integer> soldAt = new ArrayList<>();
        for (int sec = 0; sec < soldPerSec.length; sec++) {
            peak = Math.max(peak, soldPerSec[sec]);
            cumulative += soldPerSec[sec];
            if (sold90 < 0 && cumulative >= target) {
                sold90 = sec + 1;
            }
            if (soldAt.size() < MARKS_SEC.size() && sec + 1 == MARKS_SEC.get(soldAt.size())) {
                soldAt.add(cumulative);
            }
        }
        long peakOffered = 0;
        for (long o : offeredPerSec) {
            peakOffered = Math.max(peakOffered, o);
        }
        BookingService.Audit audit = bookings.audit();
        return new Result(cfg.name(), sold, sold90, soldAt, peak, sold90 < 0 ? 0 : round(target / sold90, 1),
                round(orderKept, 1), humansWithSeats, sold == 0 ? 0 : round(100.0 * botSeats / sold, 1),
                holdAttempts, staleRefusals, staleUsers,
                holdAttempts == 0 ? 0 : round(100.0 * staleRefusals / holdAttempts, 1),
                round(checkoutLatency.percentileMicros(0.50) / 1000.0, 1),
                round(checkoutLatency.percentileMicros(0.95) / 1000.0, 1),
                round(checkoutLatency.percentileMicros(0.99) / 1000.0, 1),
                shedder.shed(Priority.BROWSE), shedder.shed(Priority.CHECKOUT), timedOut, rateLimited, gaveUp,
                soldOutTold, peakOffered, audit.seatsSoldTwice(), audit.confirmedWithoutTickets()
                        + audit.paidNotConfirmed());
    }

    private static int lowerBound(long[] a, long key) {
        int lo = 0;
        int hi = a.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid] < key) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }
}
