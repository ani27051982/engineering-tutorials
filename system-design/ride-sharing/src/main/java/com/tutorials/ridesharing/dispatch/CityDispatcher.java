package com.tutorials.ridesharing.dispatch;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.location.LocationIngestor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * City-scale dispatch: candidates by road ETA, offers that time out, and two matching modes.
 *
 * <p>The basic {@link Dispatcher} reserves the nearest driver at once. At city scale three
 * things change, and this class shows each:
 * <ul>
 *   <li><b>Offers, not reservations.</b> A driver gets an offer and has {@code offerTimeout}
 *       to accept. The offer is a lease in {@link DriverLeases}; if the driver declines or
 *       never answers, the lease lapses, the driver is excluded for this trip and the trip is
 *       offered to the next best driver (re-offer). A late accept is refused by its token.</li>
 *   <li><b>Search on a stale view.</b> Availability for the search comes from a replica
 *       refreshed every {@code viewRefresh} (the index cannot be read under the lease
 *       table's lock for every request). Two requests in the same refresh interval can pick
 *       the same driver; the conditional lease write lets only one of them have it.</li>
 *   <li><b>Greedy or batched.</b> {@code GREEDY} matches each request the moment it arrives
 *       to its best free driver by ETA. {@code BATCHED} collects requests for
 *       {@code batchWindow} and solves one assignment problem ({@link Hungarian}) that
 *       minimises the total pickup ETA of the batch. Batching makes each rider wait up to
 *       one window longer for an offer but, in a crowd, gives better pickups overall,
 *       because one rider no longer takes the driver another rider needed.</li>
 * </ul>
 *
 * <p>Not thread safe: one dispatcher per city shard, driven by one loop (the simulation, or
 * a single-threaded actor in production). Leases make several such loops safe together.
 *
 * @author Animesh Kumar Dubey
 */
public final class CityDispatcher {

    /** How requests are matched. */
    public enum Mode {
        /** On arrival, best free driver by ETA. */
        GREEDY,
        /** Every batch window, minimum total ETA over all waiting requests. */
        BATCHED
    }

    /**
     * Tunables.
     *
     * @param mode            greedy or batched
     * @param candidates      nearest drivers considered per request
     * @param maxPickupMetres farthest straight-line pickup
     * @param offerTimeout    how long a driver has to accept
     * @param batchWindow     batch length (batched mode)
     * @param viewRefresh     how stale the availability view may be
     */
    public record Config(Mode mode, int candidates, long maxPickupMetres, Duration offerTimeout,
                         Duration batchWindow, Duration viewRefresh) {

        /** Validates. */
        public Config {
            if (candidates < 1) {
                throw new IllegalArgumentException("candidates must be >= 1");
            }
        }

        /**
         * @param mode the mode
         * @return the defaults with that mode: 8 candidates, 5 km, 10 s to accept, 2 s batches, 1 s view
         */
        public static Config city(Mode mode) {
            return new Config(mode, 8, 5_000, Duration.ofSeconds(10), Duration.ofSeconds(2), Duration.ofSeconds(1));
        }
    }

    /**
     * A ride request.
     *
     * @param tripId      the trip
     * @param pickup      where
     * @param requestedAt when
     */
    public record Request(String tripId, GeoPoint pickup, Instant requestedAt) {
    }

    /**
     * An offer sent to a driver's phone.
     *
     * @param tripId     the trip
     * @param driverId   the driver
     * @param token      the lease's fencing token (the phone sends it back with its answer)
     * @param etaSeconds pickup ETA when offered
     * @param etaSource  where the ETA came from
     * @param expiresAt  when the offer lapses
     */
    public record Offer(String tripId, String driverId, long token, long etaSeconds, EtaService.Source etaSource,
                        Instant expiresAt) {
    }

    private static final class Waiting {
        final Request request;
        final Set<String> excluded = new HashSet<>();

        Waiting(Request request) {
            this.request = request;
        }
    }

    private record Candidate(String driverId, long eta, EtaService.Source source) {
    }

    /** Cost of leaving a rider unmatched in a batch: above any sum of real ETAs. */
    static final long UNMATCHED = 10_000_000L;
    /** Cost of a pair that is not a candidate: never chosen. */
    static final long FORBIDDEN = 1_000_000_000_000L;

    private final LocationIngestor locations;
    private final DriverLeases leases;
    private final EtaService eta;
    private final Clock clock;
    private final Config config;
    private final LinkedHashMap<String, Waiting> waiting = new LinkedHashMap<>();
    private final Map<String, Offer> outstanding = new TreeMap<>();
    private final Map<String, Waiting> offeredFrom = new TreeMap<>();
    /** Trips with a driver on the way or on board, and the token of their assignment. */
    private final Map<String, Long> assigned = new HashMap<>();
    private Set<String> busyView = new HashSet<>();
    private Instant viewAt = Instant.MIN;
    private Instant nextBatch = Instant.MIN;
    private long offersMade;
    private long offersLapsed;
    private long declines;
    private long batches;

    /**
     * @param locations the location path (index and freshness)
     * @param leases    the authoritative driver assignments
     * @param eta       pickup ETAs
     * @param clock     injected clock
     * @param config    tunables
     */
    public CityDispatcher(LocationIngestor locations, DriverLeases leases, EtaService eta, Clock clock,
                          Config config) {
        this.locations = locations;
        this.leases = leases;
        this.eta = eta;
        this.clock = clock;
        this.config = config;
    }

    /**
     * A new request. Greedy mode offers a driver at once; batched mode waits for the batch.
     * A trip that is already waiting, offered or assigned is ignored: the queue in front of
     * dispatch may deliver a request twice, and the lease protects the driver from a second
     * trip, not the trip from a second driver.
     *
     * @param request the request
     * @return offers sent now
     */
    public List<Offer> submit(Request request) {
        String trip = request.tripId();
        if (waiting.containsKey(trip) || outstanding.containsKey(trip) || assigned.containsKey(trip)) {
            return List.of();
        }
        waiting.put(trip, new Waiting(request));
        if (config.mode() == Mode.GREEDY) {
            return matchGreedy(List.of(waiting.get(trip)));
        }
        return List.of();
    }

    /**
     * Housekeeping, called often (every second): lapse unanswered offers and re-queue their
     * trips, refresh the view, and match what is waiting (greedy) or the batch (batched).
     *
     * @return offers sent now
     */
    public List<Offer> tick() {
        Instant now = clock.instant();
        for (Offer o : new ArrayList<>(outstanding.values())) {
            if (!o.expiresAt().isAfter(now)) {
                offersLapsed++;
                leases.release(o.driverId(), o.token());
                requeue(o);
            }
        }
        refreshViewIfDue(now);
        if (config.mode() == Mode.GREEDY) {
            return matchGreedy(new ArrayList<>(waiting.values()));
        }
        if (now.isBefore(nextBatch)) {
            return List.of();
        }
        nextBatch = now.plus(config.batchWindow());
        return matchBatch(new ArrayList<>(waiting.values()));
    }

    /**
     * The driver accepts an offer.
     *
     * @param offer the offer the phone answers
     * @return the assignment, or empty if the offer had lapsed or was taken by another trip
     */
    public Optional<DriverLeases.Lease> accept(Offer offer) {
        Optional<DriverLeases.Lease> lease = leases.confirm(offer.driverId(), offer.tripId(), offer.token(),
                clock.instant());
        Offer cur = outstanding.get(offer.tripId());
        if (lease.isPresent() && cur != null && cur.token() == offer.token()) {
            outstanding.remove(offer.tripId());
            offeredFrom.remove(offer.tripId());
            assigned.put(offer.tripId(), offer.token());
        }
        return lease;
    }

    /**
     * The driver declines: free it, exclude it for this trip, and offer the trip again.
     *
     * @param offer the offer declined
     * @return offers sent now (greedy mode)
     */
    public List<Offer> decline(Offer offer) {
        Offer cur = outstanding.get(offer.tripId());
        if (cur == null || cur.token() != offer.token()) {
            return List.of(); // already lapsed and re-offered
        }
        declines++;
        leases.release(offer.driverId(), offer.token());
        Waiting w = requeue(offer);
        return config.mode() == Mode.GREEDY ? matchGreedy(List.of(w)) : List.of();
    }

    /**
     * Riders who asked at least {@code maxWait} ago and have neither a driver nor an open offer
     * give up, also those whose earlier offers were declined or lapsed.
     *
     * @param maxWait patience
     * @return the abandoned requests
     */
    public List<Request> abandon(Duration maxWait) {
        Instant cutoff = clock.instant().minus(maxWait);
        List<Request> gone = new ArrayList<>();
        waiting.values().removeIf(w -> {
            if (!w.request.requestedAt().isAfter(cutoff)) {
                gone.add(w.request);
                return true;
            }
            return false;
        });
        return gone;
    }

    /**
     * A trip ended (or was cancelled after assignment): free its driver.
     *
     * @param driverId the driver
     * @param token    the assignment's token
     * @return true if the lease was released
     */
    public boolean tripEnded(String driverId, long token) {
        assigned.values().remove(token);
        return leases.release(driverId, token);
    }

    private Waiting requeue(Offer o) {
        outstanding.remove(o.tripId());
        Waiting w = offeredFrom.remove(o.tripId());
        w.excluded.add(o.driverId());
        waiting.put(o.tripId(), w);
        return w;
    }

    private void refreshViewIfDue(Instant now) {
        if (Duration.between(viewAt, now).compareTo(config.viewRefresh()) < 0) {
            return;
        }
        Set<String> busy = new HashSet<>();
        leases.snapshot().forEach((driver, lease) -> {
            if (!leases.isFree(driver, now)) {
                busy.add(driver);
            }
        });
        busyView = busy;
        viewAt = now;
    }

    private List<Candidate> candidates(Waiting w) {
        GeoPoint pickup = w.request.pickup();
        List<NearbyDriver> near = locations.index().nearest(pickup, config.candidates(),
                id -> !busyView.contains(id) && !w.excluded.contains(id) && locations.isFresh(id),
                config.maxPickupMetres()).drivers();
        List<Candidate> out = new ArrayList<>();
        for (NearbyDriver d : near) {
            EtaService.Eta e = eta.eta(d.location(), pickup);
            out.add(new Candidate(d.driverId(), e.seconds(), e.source()));
        }
        out.sort(Comparator.comparingLong(Candidate::eta).thenComparing(Candidate::driverId));
        return out;
    }

    private List<Offer> matchGreedy(List<Waiting> inOrder) {
        Instant now = clock.instant();
        refreshViewIfDue(now);
        List<Offer> sent = new ArrayList<>();
        for (Waiting w : inOrder) {
            for (Candidate c : candidates(w)) {
                Optional<Offer> o = offer(w, c, now);
                if (o.isPresent()) {
                    sent.add(o.get());
                    break;
                }
            }
        }
        return sent;
    }

    private List<Offer> matchBatch(List<Waiting> batch) {
        if (batch.isEmpty()) {
            return List.of();
        }
        batches++;
        Instant now = clock.instant();
        List<Waiting> rows = new ArrayList<>();
        List<List<Candidate>> options = new ArrayList<>();
        for (Waiting w : batch) {
            List<Candidate> cs = candidates(w);
            if (!cs.isEmpty()) { // no candidate: nothing to decide, it waits for the next batch
                rows.add(w);
                options.add(cs);
            }
        }
        // Riders who share no candidate driver are independent problems: solve each group
        // alone (a crowd at the stadium does not make the airport's batch slower).
        int[] parent = new int[rows.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }
        Map<String, Integer> firstRowOfDriver = new TreeMap<>();
        for (int i = 0; i < rows.size(); i++) {
            for (Candidate c : options.get(i)) {
                Integer other = firstRowOfDriver.putIfAbsent(c.driverId(), i);
                if (other != null) {
                    parent[find(parent, i)] = find(parent, other);
                }
            }
        }
        Map<Integer, List<Integer>> groups = new TreeMap<>();
        for (int i = 0; i < rows.size(); i++) {
            groups.computeIfAbsent(find(parent, i), g -> new ArrayList<>()).add(i);
        }
        List<Offer> sent = new ArrayList<>();
        for (List<Integer> group : groups.values()) {
            sent.addAll(solveGroup(group, rows, options, now));
        }
        return sent;
    }

    private List<Offer> solveGroup(List<Integer> group, List<Waiting> rows, List<List<Candidate>> options,
                                   Instant now) {
        Map<String, Integer> column = new LinkedHashMap<>();
        for (int i : group) {
            for (Candidate c : options.get(i)) {
                column.putIfAbsent(c.driverId(), column.size());
            }
        }
        int n = group.size();
        int m = column.size() + n; // one "stay unmatched" column per rider
        long[][] cost = new long[n][m];
        for (int r = 0; r < n; r++) {
            java.util.Arrays.fill(cost[r], FORBIDDEN);
            cost[r][column.size() + r] = UNMATCHED;
            for (Candidate c : options.get(group.get(r))) {
                cost[r][column.get(c.driverId())] = c.eta();
            }
        }
        int[] pick = Hungarian.solve(cost);
        List<String> drivers = new ArrayList<>(column.keySet());
        List<Offer> sent = new ArrayList<>();
        for (int r = 0; r < n; r++) {
            if (pick[r] >= drivers.size()) {
                continue; // stays waiting for the next batch
            }
            String driver = drivers.get(pick[r]);
            for (Candidate c : options.get(group.get(r))) {
                if (c.driverId().equals(driver)) {
                    offer(rows.get(group.get(r)), c, now).ifPresent(sent::add);
                }
            }
        }
        return sent;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private Optional<Offer> offer(Waiting w, Candidate c, Instant now) {
        Optional<DriverLeases.Lease> lease = leases.tryOffer(c.driverId(), w.request.tripId(), now,
                config.offerTimeout());
        if (lease.isEmpty()) {
            return Optional.empty(); // the stale view said free; the lease table said no
        }
        Offer o = new Offer(w.request.tripId(), c.driverId(), lease.get().token(), c.eta(), c.source(),
                lease.get().expiresAt());
        offersMade++;
        waiting.remove(w.request.tripId());
        outstanding.put(o.tripId(), o);
        offeredFrom.put(o.tripId(), w);
        return Optional.of(o);
    }

    /** @return requests waiting for an offer */
    public int waitingCount() {
        return waiting.size();
    }

    /** @return offers waiting for an answer */
    public int outstandingCount() {
        return outstanding.size();
    }

    /** @return offers sent */
    public long offersMade() {
        return offersMade;
    }

    /** @return offers that timed out and were re-offered */
    public long offersLapsed() {
        return offersLapsed;
    }

    /** @return offers declined */
    public long declines() {
        return declines;
    }

    /** @return batches solved */
    public long batches() {
        return batches;
    }

    /** @return the configuration */
    public Config config() {
        return config;
    }
}
