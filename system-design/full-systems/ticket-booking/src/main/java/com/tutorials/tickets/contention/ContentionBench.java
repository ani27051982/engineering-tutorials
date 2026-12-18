// Author: Animesh Kumar Dubey
package com.tutorials.tickets.contention;

import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.core.Scheduler;
import com.tutorials.tickets.core.Zipf;
import com.tutorials.tickets.metrics.LatencyHistogram;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Compares the four ways of holding seats on the same contended on-sale, on a virtual
 * clock: the same buyers, arriving at the same times, choosing the same seats from the
 * same slightly stale seat map, for every strategy.
 *
 * <p>The database model is small but has the parts that matter: a connection pool (a
 * transaction keeps its connection until it ends, so a transaction waiting for a row lock
 * also holds a connection), row locks with FIFO waiters, a lock-wait timeout, deadlock
 * detection on the waits-for chain (the requester is the victim), and a round trip per
 * statement. The in-memory service is a single-threaded partition with a short service
 * time and a shorter round trip.
 *
 * @author Animesh Kumar Dubey
 */
public final class ContentionBench {

    /** The workload and the costs. */
    public static final class Workload {
        /** Hold attempts per second. */
        public double ratePerSec = 10_000;
        /** Length of the rush. */
        public long durationMicros = 3_000_000;
        /** Arena sections, rows per section, seats per row. */
        public int sections = 40;
        /** Rows per section. */
        public int rowsPerSection = 20;
        /** Seats per row. */
        public int seatsPerRow = 25;
        /** Section popularity skew. */
        public double zipf = 1.0;
        /** How old the buyer's seat map is when they click. */
        public long viewStalenessMicros = 500_000;
        /** A refused buyer picks again after this long ... */
        public long retryAfterMicros = 300_000;
        /** ... at most this many times. */
        public int retries = 2;
        /** Application to database round trip, per statement. */
        public long dbRttMicros = 1_000;
        /** Connections in the application's pool. */
        public int poolSize = 32;
        /** Lock wait timeout, and how long a request waits for a connection. */
        public long lockTimeoutMicros = 1_000_000;
        /** Application to hold service round trip. */
        public long memRttMicros = 300;
        /** Hold service time per operation (single-threaded per show). */
        public long memServiceMicros = 20;
        /** Seed. */
        public long seed = 7;

        /** @return the standard workload of the worked example */
        public static Workload standard() {
            return new Workload();
        }
    }

    /**
     * One strategy's numbers.
     *
     * @param strategy      the strategy
     * @param buyers        buyers who arrived during the rush
     * @param buyersServed  buyers who got a hold (within their three tries)
     * @param attempts      hold requests sent (tries included)
     * @param held          holds granted
     * @param taken         refused because a seat was taken (the buyer picks again)
     * @param lateConflicts of those, refused only after a first round trip had read the seats as free
     * @param timeouts      gave up waiting for a lock or a connection
     * @param deadlocks     aborted as a deadlock victim
     * @param seatsHeld     seats held at the end
     * @param holdsPerSec   holds granted per second of the rush
     * @param roundTrips    database or service round trips per attempt
     * @param maxLockQueue  most transactions waiting on one seat at once
     * @param peakPoolWait  most requests waiting for a connection at once
     * @param p50Ms         median latency of an answer
     * @param p95Ms         95th percentile
     * @param p99Ms         99th percentile
     */
    public record Result(String strategy, int buyers, int buyersServed, int attempts, int held, int taken, int lateConflicts, int timeouts,
                         int deadlocks, int seatsHeld, double holdsPerSec, double roundTrips, int maxLockQueue,
                         int peakPoolWait, double p50Ms, double p95Ms, double p99Ms) {
    }

    private enum Outcome { HELD, TAKEN, TIMEOUT, DEADLOCK }

    private record Buyer(int k, int section, int startRow, SplittableRandom rnd, int[] tries) {
    }

    private final Workload w;
    private final Strategy strategy;
    private final Scheduler s = new Scheduler();
    private final Screen screen;
    private final boolean[] taken;
    private final long[] takenAt;
    private final LatencyHistogram latency = new LatencyHistogram(1 << 17);
    private int attempts;
    private int buyers;
    private int buyersServed;
    private int held;
    private int refusedTaken;
    private int lateConflicts;
    private int timeouts;
    private int deadlocks;
    private long roundTrips;
    // database
    private int inUse;
    private final Deque<Txn> poolWaiters = new ArrayDeque<>();
    private int peakPoolWait;
    private final Txn[] lockOwner;
    private final List<Deque<Txn>> lockWaiters = new ArrayList<>();
    private int maxLockQueue;
    // in-memory node
    private long memBusyUntil;

    private final class Txn {
        final int[] seats;
        final long started;
        Buyer buyer;
        final List<Integer> locks = new ArrayList<>();
        int waitingFor = -1;
        boolean done;
        boolean recorded;
        Scheduler.Timer timer;

        Txn(int[] seats, long started) {
            this.seats = seats;
            this.started = started;
        }
    }

    private ContentionBench(Workload w, Strategy strategy) {
        this.w = w;
        this.strategy = strategy;
        this.screen = Catalog.arena("bench", "bench-venue", w.sections, w.rowsPerSection, w.seatsPerRow);
        int n = screen.capacity();
        taken = new boolean[n];
        takenAt = new long[n];
        Arrays.fill(takenAt, Long.MAX_VALUE);
        lockOwner = new Txn[n];
        for (int i = 0; i < n; i++) {
            lockWaiters.add(new ArrayDeque<>());
        }
    }

    /**
     * Runs every strategy on the same arrivals.
     *
     * @param w the workload
     * @return one result per strategy, in enum order
     */
    public static List<Result> runAll(Workload w) {
        List<Result> out = new ArrayList<>();
        for (Strategy st : Strategy.values()) {
            out.add(run(w, st));
        }
        return out;
    }

    /**
     * @param w        the workload
     * @param strategy one strategy
     * @return its numbers
     */
    public static Result run(Workload w, Strategy strategy) {
        return new ContentionBench(w, strategy).go();
    }

    private Result go() {
        SplittableRandom rnd = new SplittableRandom(w.seed);
        Zipf sections = new Zipf(w.sections, w.zipf);
        long t = 0;
        while (true) {
            t += Math.max(1, Math.round(-StrictMath.log(1 - rnd.nextDouble()) * 1e6 / w.ratePerSec));
            if (t >= w.durationMicros) {
                break;
            }
            int k = pickSize(rnd.nextDouble());
            int section = sections.next(rnd);
            int startRow = (int) Math.min(w.rowsPerSection - 1, Math.floor(-StrictMath.log(1 - rnd.nextDouble()) * 4));
            long pickSeed = rnd.nextLong();
            long at = t;
            buyers++;
            Buyer b = new Buyer(k, section, startRow, new SplittableRandom(pickSeed), new int[1]);
            s.at(at, () -> arrive(at, b));
        }
        while (s.runNext()) {
            // drain
        }
        int seatsHeld = 0;
        for (boolean b : taken) {
            seatsHeld += b ? 1 : 0;
        }
        return new Result(strategy.label(), buyers, buyersServed, attempts, held, refusedTaken, lateConflicts, timeouts, deadlocks, seatsHeld,
                held / (w.durationMicros / 1e6), attempts == 0 ? 0 : (double) roundTrips / attempts, maxLockQueue,
                peakPoolWait, latency.percentileMicros(0.50) / 1000.0, latency.percentileMicros(0.95) / 1000.0,
                latency.percentileMicros(0.99) / 1000.0);
    }

    private static int pickSize(double u) {
        return u < 0.20 ? 1 : u < 0.65 ? 2 : u < 0.80 ? 3 : 4;
    }

    private boolean looksFree(int i, long now) {
        return takenAt[i] > now - w.viewStalenessMicros;
    }

    /** Chooses k adjacent seats that look free in a view that is a little stale. */
    private int[] choose(long now, int k, int section, int startRow, SplittableRandom rnd) {
        for (int sec = section; sec < section + w.sections; sec++) {
            int sc = sec % w.sections;
            for (int dr = 0; dr < w.rowsPerSection; dr++) {
                int row = sc * w.rowsPerSection + (startRow + dr) % w.rowsPerSection;
                int first = screen.blockStart(row, 0);
                List<Integer> starts = new ArrayList<>();
                for (int p = 0; p + k <= w.seatsPerRow; p++) {
                    boolean ok = true;
                    for (int j = 0; j < k && ok; j++) {
                        ok = looksFree(first + p + j, now);
                    }
                    if (ok) {
                        starts.add(first + p);
                    }
                }
                if (!starts.isEmpty()) {
                    // buyers like the middle of a row: one of the three runs nearest the centre
                    double centre = first + w.seatsPerRow / 2.0;
                    starts.sort((a, b) -> Double.compare(Math.abs(a + k / 2.0 - centre), Math.abs(b + k / 2.0 - centre)));
                    int st = starts.get(rnd.nextInt(Math.min(3, starts.size())));
                    int[] seats = new int[k];
                    for (int j = 0; j < k; j++) {
                        seats[j] = st + j;
                    }
                    // the order the buyer clicked them in
                    for (int j = k - 1; j > 0; j--) {
                        int x = rnd.nextInt(j + 1);
                        int tmp = seats[j];
                        seats[j] = seats[x];
                        seats[x] = tmp;
                    }
                    return seats;
                }
            }
        }
        return null;
    }

    private void arrive(long now, Buyer b) {
        int[] seats = choose(now, b.k, b.section, b.startRow, b.rnd);
        if (seats == null) {
            return; // the map shows nothing left: the buyer does not send anything
        }
        attempts++;
        b.tries[0]++;
        if (strategy == Strategy.PESSIMISTIC_SORTED) {
            Arrays.sort(seats);
        }
        Txn t = new Txn(seats, now);
        t.buyer = b;
        switch (strategy) {
            case IN_MEMORY -> inMemory(t);
            default -> withConnection(t);
        }
    }

    private void finish(Txn t, Outcome o, boolean late) {
        if (t.recorded) {
            return;
        }
        t.recorded = true;
        t.done = true;
        latency.record(s.now() - t.started);
        switch (o) {
            case HELD -> {
                held++;
                buyersServed++;
            }
            case TAKEN -> {
                refusedTaken++;
                if (late) {
                    lateConflicts++;
                }
            }
            case TIMEOUT -> timeouts++;
            default -> deadlocks++;
        }
        Buyer b = t.buyer;
        if (o != Outcome.HELD && b.tries[0] <= w.retries) {
            s.schedule(w.retryAfterMicros, () -> arrive(s.now(), b));
        }
    }

    private void markTaken(int[] seats) {
        for (int i : seats) {
            taken[i] = true;
            takenAt[i] = Math.min(takenAt[i], s.now());
        }
    }

    private boolean anyTaken(int[] seats) {
        for (int i : seats) {
            if (taken[i]) {
                return true;
            }
        }
        return false;
    }

    // ---- in-memory service ---------------------------------------------------------------

    private void inMemory(Txn t) {
        roundTrips++;
        long arriveAt = s.now() + w.memRttMicros / 2;
        long start = Math.max(arriveAt, memBusyUntil);
        memBusyUntil = start + w.memServiceMicros;
        s.at(memBusyUntil, () -> {
            boolean ok = !anyTaken(t.seats);
            if (ok) {
                markTaken(t.seats);
            }
            s.schedule(w.memRttMicros / 2, () -> finish(t, ok ? Outcome.HELD : Outcome.TAKEN, false));
        });
    }

    // ---- database --------------------------------------------------------------------------

    private void withConnection(Txn t) {
        if (inUse < w.poolSize) {
            inUse++;
            onConnection(t);
            return;
        }
        poolWaiters.addLast(t);
        peakPoolWait = Math.max(peakPoolWait, poolWaiters.size());
        t.timer = s.schedule(w.lockTimeoutMicros, () -> {
            if (poolWaiters.remove(t)) {
                finish(t, Outcome.TIMEOUT, false);
            }
        });
    }

    private void releaseConnection() {
        while (!poolWaiters.isEmpty()) {
            Txn next = poolWaiters.pollFirst();
            if (next.done) {
                continue;
            }
            next.timer.cancel();
            onConnection(next);
            return;
        }
        inUse--;
    }

    private void onConnection(Txn t) {
        long half = w.dbRttMicros / 2;
        switch (strategy) {
            case HOLD_TABLE -> {
                roundTrips++;
                s.schedule(half, () -> {
                    boolean ok = !anyTaken(t.seats);
                    if (ok) {
                        markTaken(t.seats);
                    }
                    s.schedule(half, () -> {
                        releaseConnection();
                        finish(t, ok ? Outcome.HELD : Outcome.TAKEN, false);
                    });
                });
            }
            case OPTIMISTIC -> {
                roundTrips++;
                s.schedule(half, () -> {
                    boolean free = !anyTaken(t.seats); // SELECT seat, status, version
                    s.schedule(half, () -> {
                        if (!free) {
                            releaseConnection();
                            finish(t, Outcome.TAKEN, false);
                            return;
                        }
                        roundTrips++;
                        s.schedule(half, () -> {
                            boolean ok = !anyTaken(t.seats); // UPDATE ... WHERE version = ?
                            if (ok) {
                                markTaken(t.seats);
                            }
                            s.schedule(half, () -> {
                                releaseConnection();
                                finish(t, ok ? Outcome.HELD : Outcome.TAKEN, !ok);
                            });
                        });
                    });
                });
            }
            default -> {
                roundTrips++;
                s.schedule(half, () -> lockNext(t, 0));
            }
        }
    }

    /** At the database: take the row locks one by one, in the transaction's order. */
    private void lockNext(Txn t, int k) {
        if (t.done) {
            return;
        }
        if (k == t.seats.length) {
            lockedAll(t);
            return;
        }
        int seat = t.seats[k];
        Txn owner = lockOwner[seat];
        if (owner == null) {
            lockOwner[seat] = t;
            t.locks.add(seat);
            lockNext(t, k + 1);
            return;
        }
        // waits-for chain: does the owner (transitively) wait for us?
        Txn x = owner;
        for (int steps = 0; x != null && steps < 10_000; steps++) {
            if (x == t) {
                abort(t, Outcome.DEADLOCK);
                return;
            }
            x = x.waitingFor >= 0 ? lockOwner[x.waitingFor] : null;
        }
        t.waitingFor = seat;
        Deque<Txn> q = lockWaiters.get(seat);
        q.addLast(t);
        maxLockQueue = Math.max(maxLockQueue, q.size());
        t.timer = s.schedule(w.lockTimeoutMicros, () -> {
            if (!t.done && t.waitingFor == seat) {
                q.remove(t);
                abort(t, Outcome.TIMEOUT);
            }
        });
        // resumed by grant()
        t.locks.add(-1 - k); // marker: resume index
    }

    private void grant(int seat) {
        Deque<Txn> q = lockWaiters.get(seat);
        lockOwner[seat] = null;
        while (!q.isEmpty()) {
            Txn next = q.pollFirst();
            if (next.done || next.waitingFor != seat) {
                continue;
            }
            next.timer.cancel();
            next.waitingFor = -1;
            int resume = -1 - next.locks.remove(next.locks.size() - 1);
            lockOwner[seat] = next;
            next.locks.add(seat);
            lockNext(next, resume + 1);
            return;
        }
    }

    private void releaseLocks(Txn t) {
        List<Integer> mine = new ArrayList<>();
        for (int l : t.locks) {
            if (l >= 0) {
                mine.add(l);
            }
        }
        t.locks.clear();
        for (int seat : mine) {
            if (lockOwner[seat] == t) {
                grant(seat);
            }
        }
    }

    private void abort(Txn t, Outcome o) {
        // the database rolls back now; the client hears it half a round trip later
        t.waitingFor = -1;
        releaseLocks(t);
        t.done = true;
        s.schedule(w.dbRttMicros / 2, () -> {
            releaseConnection();
            finish(t, o, false);
        });
    }

    private void lockedAll(Txn t) {
        long half = w.dbRttMicros / 2;
        boolean free = !anyTaken(t.seats);
        s.schedule(half, () -> {
            if (!free) {
                roundTrips++; // ROLLBACK
                s.schedule(half, () -> {
                    releaseLocks(t);
                    s.schedule(half, () -> {
                        releaseConnection();
                        finish(t, Outcome.TAKEN, false);
                    });
                });
                return;
            }
            roundTrips += 2; // UPDATE, COMMIT
            s.schedule(w.dbRttMicros + half, () -> {
                markTaken(t.seats);
                releaseLocks(t);
                s.schedule(half, () -> {
                    releaseConnection();
                    finish(t, Outcome.HELD, false);
                });
            });
        });
    }

    /** @return the arena used by the bench (for the README numbers) */
    public static int seats(Workload w) {
        return w.sections * w.rowsPerSection * w.seatsPerRow;
    }
}
