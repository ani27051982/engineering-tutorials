// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.catalog.SeatDef;
import com.tutorials.tickets.routing.ShowRouter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The seat-hold service: temporary, expiring holds on seats, kept in memory on hold
 * nodes and partitioned by show (the way a Redis cluster with {@code SET seat token NX PX
 * ttl} per seat, or one Lua script per hold, would be used), in front of the durable
 * {@link InventoryDb}.
 *
 * <ul>
 *   <li>{@link #hold}: all seats or none, atomically on the unit's node (the node is the
 *       single writer for its units). Refused with {@code TAKEN} when any seat is sold or
 *       held, {@code LIMIT} past the per-user cap, {@code ORPHAN} when it would strand a
 *       single seat.</li>
 *   <li>Expiry: every hold has a deadline. Reads treat an expired hold as free at once
 *       (lazy expiry); the {@link #reapExpired reaper} removes expired holds and publishes
 *       the seats as free, so the seat map shows them again.</li>
 *   <li>{@link #confirm}: the sale. It succeeds only if the caller's hold token still owns
 *       every seat (or, if the hold expired or was lost, the seats are still free and are
 *       taken back), then writes SOLD to the database with a conditional write. Anything
 *       else is {@code LOST} and the caller must refund.</li>
 *   <li>{@link #free}: a cancelled booking's seats go back on sale, first in the database,
 *       then here, then on the change feed.</li>
 *   <li>A node crash loses the holds on it (they are only in memory) unless the node is
 *       replicated; SOLD is reloaded from the database, so a sale is never lost.</li>
 * </ul>
 *
 * <p>Thread-safe: each node is a monitor and every operation on a unit holds its node's
 * monitor, which is the single-writer-per-show rule of the design.
 *
 * @author Animesh Kumar Dubey
 */
public final class HoldService {

    /** Settings. */
    public static final class Config {
        /** Hold lifetime. */
        public long ttlMicros = 10 * 60 * 1_000_000L;
        /** Most seats one user may hold or own per show (0: no cap). */
        public int maxSeatsPerUser = 10;
        /** Most seats in one hold. */
        public int maxSeatsPerHold = 10;
        /** Refuse selections that strand a single seat. */
        public boolean orphanRule = true;
        /** Confirm only if the hold token still owns the seats. Off only in the bug regressions. */
        public boolean confirmChecksToken = true;
        /** When a hold expired or was lost but its seats are still free, confirm takes them back. */
        public boolean reacquireOnConfirm = true;
        /** Each node has a synchronous replica that takes over on a crash. */
        public boolean replicated = false;
        /**
         * Every show's version starts here. The counters live in memory, so the service sets
         * this to the clock at start-up: versions then never repeat after a restart, and a seat
         * map from before it is seen as too old. 0 in the simulations.
         */
        public long firstVersion = 0;
    }

    /** Outcome of a hold attempt. */
    public enum Outcome {
        /** The seats are held for the caller. */
        HELD,
        /** At least one seat is sold or held by someone else. */
        TAKEN,
        /** The selection would strand a single seat. */
        ORPHAN,
        /** The user would exceed the per-user cap. */
        LIMIT,
        /** Unknown show or seat, duplicates, too many seats. */
        INVALID,
        /** The seats span two units of a split show. */
        CROSSES_SHARD,
        /** The owning node is down. */
        NODE_DOWN
    }

    /**
     * Result of {@link #hold}.
     *
     * @param outcome   what happened
     * @param token     the hold token when {@code HELD}
     * @param expiresAt hold deadline in microseconds when {@code HELD}
     * @param conflicts seat ids that were taken (for {@code TAKEN}) or would be stranded
     * @param detail    a human-readable reason
     */
    public record HoldResult(Outcome outcome, String token, long expiresAt, List<String> conflicts, String detail) {
    }

    /** Outcome of a confirm. */
    public enum ConfirmOutcome {
        /** The token owned every seat; they are sold. */
        CONFIRMED,
        /** The hold had expired or been lost, but the seats were still free; they are sold. */
        REACQUIRED,
        /** Some seat is held by someone else or sold: refund. */
        LOST,
        /** The owning node is down: retry later. */
        NODE_DOWN
    }

    /**
     * Result of {@link #confirm}.
     *
     * @param outcome   what happened
     * @param conflicts seat ids that were taken
     * @param versions  the row version of each seat after the sale (empty when not sold);
     *                  {@link #free} asks for them
     */
    public record ConfirmResult(ConfirmOutcome outcome, List<String> conflicts, List<Long> versions) {
    }

    private static final class Hold {
        final String token;
        final String unitKey;
        final int[] seats;
        final String userId;
        long expiresAt;

        Hold(String token, String unitKey, int[] seats, String userId, long expiresAt) {
            this.token = token;
            this.unitKey = unitKey;
            this.seats = seats;
            this.userId = userId;
            this.expiresAt = expiresAt;
        }
    }

    private record Deadline(long at, String token) {
    }

    /** One show, or one slice of a split show. */
    static final class Unit {
        final String showId;
        final String key;
        final String[] token;
        final long[] expiry;
        /** Who bought each seat, or null: the mirror of SOLD in the database. */
        final String[] buyer;
        final Map<String, Hold> holds = new HashMap<>();
        final PriorityQueue<Deadline> deadlines = new PriorityQueue<>((a, b) -> Long.compare(a.at, b.at));
        final Map<String, Integer> seatsByUser = new HashMap<>();

        Unit(String showId, String key, int capacity) {
            this.showId = showId;
            this.key = key;
            token = new String[capacity];
            expiry = new long[capacity];
            buyer = new String[capacity];
        }

        boolean sold(int i) {
            return buyer[i] != null;
        }

        /** Notes who owns a seat now (null: nobody) and keeps the per-user counts right. */
        void setBuyer(int i, String userId) {
            count(buyer[i], -1);
            count(userId, 1);
            buyer[i] = userId;
        }

        void count(String userId, int seats) {
            if (userId == null) {
                return;
            }
            int n = seatsByUser.getOrDefault(userId, 0) + seats;
            if (n > 0) {
                seatsByUser.put(userId, n);
            } else {
                seatsByUser.remove(userId);
            }
        }

        boolean liveHold(int i, long now) {
            return token[i] != null && expiry[i] > now;
        }

        boolean taken(int i, long now) {
            return sold(i) || liveHold(i, now);
        }

        Unit copy() {
            Unit u = new Unit(showId, key, token.length);
            System.arraycopy(token, 0, u.token, 0, token.length);
            System.arraycopy(expiry, 0, u.expiry, 0, expiry.length);
            System.arraycopy(buyer, 0, u.buyer, 0, buyer.length);
            for (Hold h : holds.values()) {
                Hold c = new Hold(h.token, h.unitKey, h.seats, h.userId, h.expiresAt);
                u.holds.put(c.token, c);
                u.addDeadline(c);
            }
            u.seatsByUser.putAll(seatsByUser);
            return u;
        }

        void addDeadline(Hold h) {
            deadlines.add(new Deadline(h.expiresAt, h.token));
        }
    }

    /** A hold node: a monitor with the units it owns. */
    static final class Node {
        final String id;
        boolean up = true;
        int epoch = 1;
        Map<String, Unit> units = new HashMap<>();
        Map<String, Unit> replica = new HashMap<>();
        long ops;

        Node(String id) {
            this.id = id;
        }
    }

    private final Catalog catalog;
    private final ShowRouter router;
    private final InventoryDb db;
    private final Config config;
    private final Supplier<String> tokens;
    private final Map<String, Node> nodes = new TreeMap<>();
    private final List<SeatListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, AtomicLong> versions = new HashMap<>();
    private final Map<String, String> tokenUnit = new java.util.concurrent.ConcurrentHashMap<>();

    private final AtomicLong created = new AtomicLong();
    private final AtomicLong refusedTaken = new AtomicLong();
    private final AtomicLong refusedOrphan = new AtomicLong();
    private final AtomicLong refusedLimit = new AtomicLong();
    private final AtomicLong refusedNodeDown = new AtomicLong();
    private final AtomicLong released = new AtomicLong();
    private final AtomicLong expired = new AtomicLong();
    private final AtomicLong confirmed = new AtomicLong();
    private final AtomicLong reacquired = new AtomicLong();
    private final AtomicLong lost = new AtomicLong();
    private final AtomicLong lostInCrash = new AtomicLong();
    private final AtomicLong seatsFreed = new AtomicLong();

    /**
     * @param catalog shows and seat maps
     * @param router  show to node routing
     * @param db      the durable inventory
     * @param config  settings
     * @param tokens  source of hold tokens (unguessable in the server, a counter in simulations)
     */
    public HoldService(Catalog catalog, ShowRouter router, InventoryDb db, Config config, Supplier<String> tokens) {
        this.catalog = catalog;
        this.router = router;
        this.db = db;
        this.config = config;
        this.tokens = tokens;
        for (String n : router.allNodes()) {
            nodes.put(n, new Node(n));
        }
    }

    /**
     * @param catalog shows and seat maps
     * @param router  show to node routing
     * @param db      the durable inventory
     * @param config  settings
     * @return a service whose tokens are {@code h1, h2, ...} (deterministic, for simulations)
     */
    public static HoldService withCounterTokens(Catalog catalog, ShowRouter router, InventoryDb db, Config config) {
        AtomicLong n = new AtomicLong();
        return new HoldService(catalog, router, db, config, () -> "h" + n.incrementAndGet());
    }

    /** @param l receives every seat change */
    public void addListener(SeatListener l) {
        listeners.add(l);
    }

    /** @return the settings (mutable) */
    public Config config() {
        return config;
    }

    /** @return the router */
    public ShowRouter router() {
        return router;
    }

    /** @return the database */
    public InventoryDb db() {
        return db;
    }

    /** @return the catalogue */
    public Catalog catalog() {
        return catalog;
    }

    private Node node(String unitKey) {
        String id = router.nodeFor(unitKey);
        return nodes.computeIfAbsent(id, Node::new);
    }

    /** Caller holds the node's monitor. */
    private Unit unit(Node n, String unitKey, String showId, Screen screen) {
        Unit u = n.units.get(unitKey);
        if (u == null) {
            u = new Unit(showId, unitKey, screen.capacity());
            for (int i : db.soldSeats(showId)) {
                InventoryDb.Sale s = db.sale(showId, i);
                if (s != null && unitKey.equals(router.unitKey(showId, screen.seats().get(i).row(),
                        screen.rows().size()))) {
                    u.setBuyer(i, s.userId());
                }
            }
            n.units.put(unitKey, u);
            if (config.replicated) {
                n.replica.put(unitKey, u.copy());
            }
        }
        return u;
    }

    /** The unit and, on a replicated node, its copy: every change goes to both. */
    private List<Unit> copies(Node n, Unit u) {
        return config.replicated ? List.of(u, n.replica.get(u.key)) : List.of(u);
    }

    private AtomicLong versionOf(String showId) {
        synchronized (versions) {
            return versions.computeIfAbsent(showId, k -> new AtomicLong(config.firstVersion));
        }
    }

    /**
     * @param showId show
     * @return the show's current version (one per seat change)
     */
    public long version(String showId) {
        return versionOf(showId).get();
    }

    /** One change at a time per show: the slices of a split show publish from several nodes. */
    private void publish(String showId, int seat, SeatStatus status, long now) {
        AtomicLong version = versionOf(showId);
        synchronized (version) {
            long v = version.incrementAndGet();
            for (SeatListener l : listeners) {
                l.onChange(showId, seat, status, v, now);
            }
        }
    }

    private Screen screen(String showId) {
        return catalog.show(showId) == null ? null : catalog.screenOf(showId);
    }

    /**
     * Holds seats for a user, all or none.
     *
     * @param showId  show
     * @param seatIds seat ids, for example {@code ["J5", "J6"]}
     * @param userId  buyer
     * @param now     microseconds
     * @return the result
     */
    public HoldResult hold(String showId, List<String> seatIds, String userId, long now) {
        Screen screen = screen(showId);
        if (screen == null) {
            return invalid("no show " + showId);
        }
        if (seatIds == null || seatIds.isEmpty() || seatIds.size() > config.maxSeatsPerHold) {
            return invalid("choose 1 to " + config.maxSeatsPerHold + " seats");
        }
        if (new LinkedHashSet<>(seatIds).size() != seatIds.size()) {
            return invalid("a seat appears twice");
        }
        int[] seats = new int[seatIds.size()];
        String unitKey = null;
        for (int k = 0; k < seats.length; k++) {
            SeatDef s = screen.seat(seatIds.get(k));
            if (s == null) {
                return invalid("no seat " + seatIds.get(k) + " in " + showId);
            }
            seats[k] = s.index();
            String key = router.unitKey(showId, s.row(), screen.rows().size());
            if (unitKey == null) {
                unitKey = key;
            } else if (!unitKey.equals(key)) {
                return new HoldResult(Outcome.CROSSES_SHARD, null, 0, List.of(),
                        "this show is sold by section: choose seats in one section");
            }
        }
        Node n = node(unitKey);
        synchronized (n) {
            n.ops++;
            if (!n.up) {
                refusedNodeDown.incrementAndGet();
                return new HoldResult(Outcome.NODE_DOWN, null, 0, List.of(), "hold node " + n.id + " is down");
            }
            Unit u = unit(n, unitKey, showId, screen);
            List<String> conflicts = new ArrayList<>();
            for (int k = 0; k < seats.length; k++) {
                if (u.taken(seats[k], now)) {
                    conflicts.add(seatIds.get(k));
                }
            }
            if (!conflicts.isEmpty()) {
                refusedTaken.incrementAndGet();
                return new HoldResult(Outcome.TAKEN, null, 0, conflicts, "already taken");
            }
            if (overCap(u, userId, seats.length)) {
                reap(n, u, now); // holds that ran out, but were not reaped yet, must not count
            }
            if (overCap(u, userId, seats.length)) {
                refusedLimit.incrementAndGet();
                return new HoldResult(Outcome.LIMIT, null, 0, List.of(),
                        "at most " + config.maxSeatsPerUser + " seats per person for this show");
            }
            if (config.orphanRule) {
                int stranded = OrphanRule.check(screen, i -> u.taken(i, now), seats);
                if (stranded >= 0) {
                    refusedOrphan.incrementAndGet();
                    return new HoldResult(Outcome.ORPHAN, null, 0, List.of(screen.seats().get(stranded).id()),
                            "this selection would leave seat " + screen.seats().get(stranded).id() + " empty and alone");
                }
            }
            clearExpired(n, u, seats, now);
            String token = tokens.get();
            long expiresAt = now + config.ttlMicros;
            tokenUnit.put(token, unitKey);
            applyHold(u, new Hold(token, unitKey, seats.clone(), userId, expiresAt));
            if (config.replicated) {
                applyHold(n.replica.get(unitKey), new Hold(token, unitKey, seats.clone(), userId, expiresAt));
            }
            created.incrementAndGet();
            for (int s : seats) {
                publish(showId, s, SeatStatus.HELD, now);
            }
            return new HoldResult(Outcome.HELD, token, expiresAt, List.of(), "held");
        }
    }

    private boolean overCap(Unit u, String userId, int more) {
        return config.maxSeatsPerUser > 0
                && u.seatsByUser.getOrDefault(userId, 0) + more > config.maxSeatsPerUser;
    }

    private static HoldResult invalid(String why) {
        return new HoldResult(Outcome.INVALID, null, 0, List.of(), why);
    }

    private static void applyHold(Unit u, Hold h) {
        for (int s : h.seats) {
            u.token[s] = h.token;
            u.expiry[s] = h.expiresAt;
        }
        u.holds.put(h.token, h);
        u.addDeadline(h);
        u.count(h.userId, h.seats.length);
    }

    /** Removes a hold's bookkeeping (not its seats' sold flags). */
    private static void dropHold(Unit u, Hold h) {
        if (h == null || u.holds.remove(h.token) == null) {
            return;
        }
        for (int s : h.seats) {
            if (h.token.equals(u.token[s])) {
                u.token[s] = null;
                u.expiry[s] = 0;
            }
        }
        u.count(h.userId, -h.seats.length);
    }

    /**
     * Removes an expired hold from the unit (and its replica) and publishes its seats as
     * free, except the seats in {@code except} (which the caller is about to take). Caller
     * holds the node's monitor.
     */
    private void expireHold(Node node, Unit u, Hold h, long now, int[] except) {
        dropHold(u, h);
        tokenUnit.remove(h.token);
        if (config.replicated) {
            Unit r = node.replica.get(u.key);
            dropHold(r, r.holds.get(h.token));
        }
        expired.incrementAndGet();
        for (int s : h.seats) {
            boolean reused = false;
            if (except != null) {
                for (int e : except) {
                    reused |= e == s;
                }
            }
            if (!reused && !u.sold(s) && u.token[s] == null) {
                publish(u.showId, s, SeatStatus.FREE, now);
            }
        }
    }

    /** Drops every expired hold on these seats (lazy expiry before they are reused). */
    private void clearExpired(Node node, Unit u, int[] seats, long now) {
        for (int s : seats) {
            String old = u.token[s];
            if (old != null && u.expiry[s] <= now) {
                Hold h = u.holds.get(old);
                if (h != null) {
                    expireHold(node, u, h, now, seats);
                } else {
                    u.token[s] = null;
                }
            }
        }
    }

    private Hold findHold(String showId, String token, long now) {
        String unitKey = token == null ? null : tokenUnit.get(token);
        if (unitKey == null) {
            return null;
        }
        Node n = node(unitKey);
        synchronized (n) {
            Unit u = n.units.get(unitKey);
            Hold h = u == null ? null : u.holds.get(token);
            return h != null && u.showId.equals(showId) ? h : null;
        }
    }

    /**
     * Releases a hold (the buyer changed their mind, or the payment was declined).
     *
     * @param showId show
     * @param token  hold token
     * @param now    microseconds
     * @return true if a live hold was released
     */
    public boolean release(String showId, String token, long now) {
        Hold found = findHold(showId, token, now);
        if (found == null) {
            return false;
        }
        Node n = node(found.unitKey);
        synchronized (n) {
            n.ops++;
            Unit u = n.units.get(found.unitKey);
            Hold h = u == null ? null : u.holds.get(token);
            if (!n.up || h == null) {
                return false;
            }
            boolean live = h.expiresAt > now;
            dropHold(u, h);
            tokenUnit.remove(token);
            if (config.replicated) {
                Unit r = n.replica.get(found.unitKey);
                dropHold(r, r.holds.get(token));
            }
            released.incrementAndGet();
            for (int s : h.seats) {
                if (!u.sold(s)) {
                    publish(showId, s, SeatStatus.FREE, now);
                }
            }
            return live;
        }
    }

    /**
     * Extends a live hold, for example when the buyer reaches the payment page.
     *
     * @param showId    show
     * @param token     hold token
     * @param expiresAt new deadline (never earlier than the current one)
     * @param now       microseconds
     * @return true if the hold was live and now lasts until {@code expiresAt}
     */
    public boolean extend(String showId, String token, long expiresAt, long now) {
        Hold found = findHold(showId, token, now);
        if (found == null) {
            return false;
        }
        Node n = node(found.unitKey);
        synchronized (n) {
            Unit u = n.units.get(found.unitKey);
            Hold h = u == null ? null : u.holds.get(token);
            if (!n.up || h == null || h.expiresAt <= now) {
                return false;
            }
            for (Unit x : copies(n, u)) {
                Hold hx = x.holds.get(token);
                hx.expiresAt = Math.max(hx.expiresAt, expiresAt);
                for (int s : hx.seats) {
                    x.expiry[s] = hx.expiresAt;
                }
                x.addDeadline(hx);
            }
            return true;
        }
    }

    /**
     * Who holds what, for checkout: the seats and owner of a live hold.
     *
     * @param showId show
     * @param token  hold token
     * @param now    microseconds
     * @return seat ids and user, or null when the hold is unknown or expired
     */
    public Map<String, Object> describeHold(String showId, String token, long now) {
        Hold h = findHold(showId, token, now);
        if (h == null || h.expiresAt <= now) {
            return null;
        }
        Screen screen = catalog.screenOf(showId);
        List<String> ids = new ArrayList<>();
        long amount = 0;
        for (int s : h.seats) {
            ids.add(screen.seats().get(s).id());
            amount += screen.seats().get(s).priceMinor();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", h.userId);
        m.put("seats", ids);
        m.put("amountMinor", amount);
        m.put("expiresAt", h.expiresAt);
        return m;
    }

    /**
     * Sells the seats of a hold to a booking. Safe to repeat: when the database already has
     * every seat sold to this booking, the answer is {@code CONFIRMED} again.
     *
     * @param showId    show
     * @param seatIds   the booking's seats (the booking row keeps them, so a hold lost in a
     *                  crash can still be confirmed if the seats are free)
     * @param token     the booking's hold token
     * @param bookingId booking
     * @param userId    buyer
     * @param now       microseconds
     * @return the result; {@code LOST} means refund
     */
    public ConfirmResult confirm(String showId, List<String> seatIds, String token, String bookingId, String userId,
                                 long now) {
        Screen screen = catalog.screenOf(showId);
        int[] seats = indexes(screen, seatIds);
        String unitKey = router.unitKey(showId, screen.seats().get(seats[0]).row(), screen.rows().size());
        Node n = node(unitKey);
        synchronized (n) {
            n.ops++;
            if (soldTo(showId, seats, bookingId)) {
                // A repeat after a break: its own sale must not look like somebody else's.
                if (n.up) {
                    Unit u = unit(n, unitKey, showId, screen);
                    for (int s : seats) {
                        if (!u.sold(s)) { // the first try broke off between the database and here
                            mirrorSale(n, u, seats, token, userId, now);
                            break;
                        }
                    }
                }
                return new ConfirmResult(ConfirmOutcome.CONFIRMED, List.of(), db.versions(showId, seats));
            }
            if (!n.up) {
                return new ConfirmResult(ConfirmOutcome.NODE_DOWN, List.of(), List.of());
            }
            Unit u = unit(n, unitKey, showId, screen);
            boolean ownsAll = true;
            List<String> conflicts = new ArrayList<>();
            for (int k = 0; k < seats.length; k++) {
                int s = seats[k];
                boolean mine = token.equals(u.token[s]) && u.expiry[s] > now && !u.sold(s);
                if (!mine) {
                    ownsAll = false;
                    if (u.taken(s, now)) {
                        conflicts.add(seatIds.get(k));
                    }
                }
            }
            ConfirmOutcome outcome;
            if (!config.confirmChecksToken) {
                outcome = ConfirmOutcome.CONFIRMED; // the bug: a blind write over whoever holds the seats now
            } else if (ownsAll) {
                outcome = ConfirmOutcome.CONFIRMED;
            } else if (conflicts.isEmpty() && config.reacquireOnConfirm) {
                outcome = ConfirmOutcome.REACQUIRED;
            } else {
                lost.incrementAndGet();
                return new ConfirmResult(ConfirmOutcome.LOST, conflicts, List.of());
            }
            int clash = db.markSold(showId, screen.capacity(), seats, bookingId, userId, now);
            if (clash >= 0) {
                lost.incrementAndGet();
                for (Unit x : copies(n, u)) {
                    x.setBuyer(clash, db.sale(showId, clash).userId()); // the mirror was behind the database
                }
                return new ConfirmResult(ConfirmOutcome.LOST, List.of(screen.seats().get(clash).id()), List.of());
            }
            mirrorSale(n, u, seats, token, userId, now);
            if (outcome == ConfirmOutcome.REACQUIRED) {
                reacquired.incrementAndGet();
            } else {
                confirmed.incrementAndGet();
            }
            return new ConfirmResult(outcome, List.of(), db.versions(showId, seats));
        }
    }

    private static int[] indexes(Screen screen, List<String> seatIds) {
        int[] seats = new int[seatIds.size()];
        for (int k = 0; k < seats.length; k++) {
            seats[k] = screen.seat(seatIds.get(k)).index();
        }
        return seats;
    }

    /** The database has the sale: drops the hold, notes the buyer and tells the change feed. */
    private void mirrorSale(Node n, Unit u, int[] seats, String token, String userId, long now) {
        Hold mine = u.holds.get(token);
        if (mine != null) {
            for (Unit x : copies(n, u)) {
                dropHold(x, x.holds.get(token));
            }
            tokenUnit.remove(token);
        }
        for (int s : seats) {
            String other = u.token[s];
            Hold h = other == null ? null : u.holds.get(other);
            if (h != null) {
                // An expired hold (reacquire), or, with the token check off, a live one: the bug.
                expireHold(n, u, h, now, seats);
            }
        }
        for (Unit x : copies(n, u)) {
            for (int s : seats) {
                x.token[s] = null;
                x.setBuyer(s, userId);
            }
        }
        for (int s : seats) {
            publish(u.showId, s, SeatStatus.SOLD, now);
        }
    }

    /**
     * Puts the seats of a cancelled booking back on sale. The database comes first, with a
     * conditional write (still sold to this booking, still the version of its sale); then this
     * node's mirror and the buyer's seat count; then the change feed. Safe to repeat: whatever
     * the first try left undone is done by the next, and a seat that somebody else has bought
     * since is not touched.
     *
     * <p>Works while the node is down, too: the database is what counts, and the node loads
     * SOLD from it when it is back.
     *
     * @param showId    show
     * @param seatIds   the booking's seats
     * @param bookingId the cancelled booking
     * @param versions  {@link ConfirmResult#versions} of its sale
     * @param now       microseconds
     */
    public void free(String showId, List<String> seatIds, String bookingId, List<Long> versions, long now) {
        Screen screen = catalog.screenOf(showId);
        int[] seats = indexes(screen, seatIds);
        String unitKey = router.unitKey(showId, screen.seats().get(seats[0]).row(), screen.rows().size());
        Node n = node(unitKey);
        synchronized (n) {
            n.ops++;
            Unit u = n.up ? unit(n, unitKey, showId, screen) : null;
            seatsFreed.addAndGet(db.freeSold(showId, seats, bookingId, versions, now));
            for (int s : seats) {
                InventoryDb.Sale sale = db.sale(showId, s);
                if (u != null) {
                    for (Unit x : copies(n, u)) {
                        x.setBuyer(s, sale == null ? null : sale.userId());
                    }
                }
                if (sale == null && (u == null || !u.liveHold(s, now))) {
                    publish(showId, s, SeatStatus.FREE, now);
                }
            }
        }
    }

    /** @return seats put back on sale by cancels so far */
    public long seatsFreed() {
        return seatsFreed.get();
    }

    private boolean soldTo(String showId, int[] seats, String bookingId) {
        for (int s : seats) {
            InventoryDb.Sale sale = db.sale(showId, s);
            if (sale == null || !sale.bookingId().equals(bookingId)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The reaper: removes every hold whose deadline has passed and publishes its seats as
     * free. Runs every few seconds; reads already treat an expired hold as free, so the
     * reaper is what makes the seat map and the per-user counts catch up.
     *
     * @param now microseconds
     * @return holds removed
     */
    public int reapExpired(long now) {
        int n = 0;
        for (Node node : nodes.values()) {
            synchronized (node) {
                if (!node.up) {
                    continue;
                }
                for (Unit u : node.units.values()) {
                    n += reap(node, u, now);
                }
            }
        }
        return n;
    }

    private int reap(Node node, Unit u, long now) {
        int n = 0;
        while (!u.deadlines.isEmpty() && u.deadlines.peek().at <= now) {
            Hold h = u.holds.get(u.deadlines.poll().token);
            if (h == null || h.expiresAt > now) {
                continue; // released, confirmed, taken over or extended since
            }
            expireHold(node, u, h, now, null);
            n++;
        }
        return n;
    }

    /**
     * @param showId    show
     * @param seatIndex seat
     * @param now       microseconds
     * @return the seat's status right now (an expired hold counts as free)
     */
    public SeatStatus status(String showId, int seatIndex, long now) {
        Screen screen = catalog.screenOf(showId);
        String unitKey = router.unitKey(showId, screen.seats().get(seatIndex).row(), screen.rows().size());
        Node n = node(unitKey);
        synchronized (n) {
            if (!n.up) {
                return db.sale(showId, seatIndex) != null ? SeatStatus.SOLD : SeatStatus.FREE;
            }
            Unit u = unit(n, unitKey, showId, screen);
            return u.sold(seatIndex) ? SeatStatus.SOLD : u.liveHold(seatIndex, now) ? SeatStatus.HELD : SeatStatus.FREE;
        }
    }

    /**
     * The whole show at once, for the seat map.
     *
     * @param showId show
     * @param now    microseconds
     * @return one status per seat index
     */
    public SeatStatus[] snapshot(String showId, long now) {
        Screen screen = catalog.screenOf(showId);
        SeatStatus[] out = new SeatStatus[screen.capacity()];
        int shards = router.shards(showId);
        for (int k = 0; k < shards; k++) {
            String unitKey = shards == 1 ? showId : showId + "#" + k;
            Node n = node(unitKey);
            synchronized (n) {
                Unit u = n.up ? unit(n, unitKey, showId, screen) : null;
                for (SeatDef s : screen.seats()) {
                    if (shards > 1 && !unitKey.equals(router.unitKey(showId, s.row(), screen.rows().size()))) {
                        continue;
                    }
                    int i = s.index();
                    out[i] = u == null ? (db.sale(showId, i) != null ? SeatStatus.SOLD : SeatStatus.FREE)
                            : u.sold(i) ? SeatStatus.SOLD : u.liveHold(i, now) ? SeatStatus.HELD : SeatStatus.FREE;
                }
            }
        }
        return out;
    }

    /**
     * Crashes a node. Without a replica its holds are gone (SOLD is in the database and
     * comes back), and their seats are published as free, as the seat map now shows them;
     * with one, the replica takes over and nothing is lost.
     *
     * @param nodeId node
     * @param now    microseconds
     * @return holds lost
     */
    public int crash(String nodeId, long now) {
        Node n = nodes.get(nodeId);
        if (n == null) {
            throw new java.util.NoSuchElementException("no node " + nodeId);
        }
        synchronized (n) {
            if (config.replicated) {
                n.units = n.replica;
                n.replica = new HashMap<>();
                for (Map.Entry<String, Unit> e : n.units.entrySet()) {
                    n.replica.put(e.getKey(), e.getValue().copy());
                }
                n.epoch++;
                return 0;
            }
            int lostHolds = 0;
            for (Unit u : n.units.values()) {
                for (Hold h : u.holds.values()) {
                    if (h.expiresAt > now) {
                        lostHolds++;
                    }
                    tokenUnit.remove(h.token);
                    for (int s : h.seats) {
                        publish(u.showId, s, SeatStatus.FREE, now);
                    }
                }
            }
            n.units = new HashMap<>();
            n.up = false;
            lostInCrash.addAndGet(lostHolds);
            return lostHolds;
        }
    }

    /**
     * Brings a crashed node back, empty; units reload SOLD from the database on first use.
     *
     * @param nodeId node
     * @param now    microseconds
     */
    public void restart(String nodeId, long now) {
        Node n = nodes.get(nodeId);
        synchronized (n) {
            n.up = true;
            n.epoch++;
        }
    }

    /**
     * After the router changed (a node added or removed), moves every unit to its new
     * owner with its holds: the old owner stops serving it, the new one gets a copy.
     *
     * <p>Not a live move: between the router change and the end of this call a request would
     * find an empty unit on the new owner and could hold a seat that is already held. Stop
     * requests for the moving shows first. The HTTP service never adds a node.
     *
     * @return units moved
     */
    public int rebalance() {
        for (String id : router.allNodes()) {
            nodes.computeIfAbsent(id, Node::new);
        }
        int moved = 0;
        for (Node from : List.copyOf(nodes.values())) {
            List<Unit> leaving = new ArrayList<>();
            synchronized (from) {
                for (Unit u : List.copyOf(from.units.values())) {
                    if (!router.nodeFor(u.key).equals(from.id)) {
                        from.units.remove(u.key);
                        from.replica.remove(u.key);
                        leaving.add(u);
                    }
                }
            }
            for (Unit u : leaving) {
                Node to = node(u.key);
                synchronized (to) {
                    to.units.put(u.key, u);
                    if (config.replicated) {
                        to.replica.put(u.key, u.copy());
                    }
                }
                moved++;
            }
        }
        return moved;
    }

    /** @return node id to live holds on it */
    public Map<String, Integer> holdsPerNode() {
        Map<String, Integer> out = new TreeMap<>();
        for (Node n : nodes.values()) {
            synchronized (n) {
                int c = 0;
                for (Unit u : n.units.values()) {
                    c += u.holds.size();
                }
                out.put(n.id, c);
            }
        }
        return out;
    }

    /**
     * @param now microseconds
     * @return live (unexpired) holds across all nodes
     */
    public int liveHolds(long now) {
        int c = 0;
        for (Node n : nodes.values()) {
            synchronized (n) {
                for (Unit u : n.units.values()) {
                    for (Hold h : u.holds.values()) {
                        if (h.expiresAt > now) {
                            c++;
                        }
                    }
                }
            }
        }
        return c;
    }

    /** @return node id to up (1) or down (0) */
    public Map<String, Integer> nodesUp() {
        Map<String, Integer> out = new TreeMap<>();
        for (Node n : nodes.values()) {
            synchronized (n) {
                out.put(n.id, n.up ? 1 : 0);
            }
        }
        return out;
    }

    /** @return counter name to value, for /metrics and the reports */
    public Map<String, Long> counters() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("created", created.get());
        m.put("refused_taken", refusedTaken.get());
        m.put("refused_orphan", refusedOrphan.get());
        m.put("refused_limit", refusedLimit.get());
        m.put("refused_node_down", refusedNodeDown.get());
        m.put("released", released.get());
        m.put("expired", expired.get());
        m.put("confirmed", confirmed.get());
        m.put("reacquired", reacquired.get());
        m.put("lost", lost.get());
        m.put("lost_in_crash", lostInCrash.get());
        return m;
    }
}
