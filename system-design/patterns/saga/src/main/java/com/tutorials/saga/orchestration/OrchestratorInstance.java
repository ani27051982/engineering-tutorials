package com.tutorials.saga.orchestration;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.core.Scheduler.Timer;
import com.tutorials.saga.core.Step;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.orchestration.LeaseTable.Lease;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One orchestrator process. It owns some partitions (by lease) and drives every saga in
 * them: it sends a step's command, waits for the reply with a per-step timeout, retries
 * with jittered back-off, moves to the next step, or compensates.
 *
 * <p>Rules it follows:
 * <ul>
 *   <li><b>Write ahead.</b> Every state change and every attempt is written to the saga
 *       log, fenced by the partition's token, <em>before</em> the command is sent. If the
 *       write is refused, nothing is sent and the partition is dropped.</li>
 *   <li><b>Same id on every retry.</b> A retry sends the same command id, so the
 *       participant replays its first answer instead of acting twice, and a late reply to
 *       attempt 1 still counts while attempt 2 is in flight.</li>
 *   <li><b>Ignore what does not fit.</b> A reply for another step, or for a saga this
 *       instance no longer owns, is dropped (duplicates and reordering make these common).</li>
 *   <li><b>Pivot.</b> Before the charge, a failure (out of stock, no answer after the last
 *       attempt, a cancel request) compensates. After the charge succeeded, steps are only
 *       retried.</li>
 *   <li><b>Leases.</b> Every third of the lease time it heartbeats, renews its leases,
 *       computes which partitions it should own (rendezvous hashing over live instances),
 *       hands off the ones it should not, and takes the free ones it should. Taking a
 *       partition means raising the log's fencing token, then reading its open sagas from
 *       the log and resending each one's current command.</li>
 * </ul>
 * Between two lease checks it may act on a lease that has just expired (after a long GC
 * pause, for example); fencing is what makes that harmless.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrchestratorInstance {

    private final String id;
    private final OrchestratorCluster c;
    private final Map<Integer, Lease> owned = new TreeMap<>();
    private final Map<String, SagaRecord> cache = new HashMap<>();
    private final Map<String, Timer> timers = new HashMap<>();
    private final List<Runnable> stashedWork = new ArrayList<>();
    private Runnable stashedTick;
    private int incarnation;
    private String session;
    private boolean crashed = true;
    private boolean paused;
    private long resumed;
    private long retries;
    private long timeouts;
    private long staleReplies;
    private long handoffs;
    private long lostLeases;
    private long fencedWrites;
    private long stuckFlagged;

    OrchestratorInstance(String id, OrchestratorCluster cluster) {
        this.id = id;
        this.c = cluster;
    }

    // ------------------------------------------------------------------ life cycle

    /** Starts (or restarts after a crash) with empty memory. */
    public void start() {
        boot();
        tick();
        sweepLoop();
    }

    /**
     * First half of a start: a new session and a heartbeat, so that instances started
     * together see each other before any of them computes its share of the partitions.
     */
    void boot() {
        crashed = false;
        paused = false;
        incarnation++;
        session = id + "/" + incarnation;
        owned.clear();
        cache.clear();
        timers.clear();
        stashedWork.clear();
        stashedTick = null;
        c.leases.heartbeat(id, session, c.scheduler.now(), c.config.leaseTtl);
        c.event(null, "instance started", "instance", id, "session", session);
    }

    /** Second half of a start: take this instance's share and start the sweeper. */
    void run() {
        tick();
        sweepLoop();
    }

    /**
     * Stops at once: memory, timers and leases are simply abandoned (the leases expire).
     *
     * @return the partitions it owned
     */
    public List<Integer> crash() {
        List<Integer> had = new ArrayList<>(owned.keySet());
        crashed = true;
        timers.values().forEach(Timer::cancel);
        timers.clear();
        cache.clear();
        owned.clear();
        stashedWork.clear();
        stashedTick = null;
        c.event(null, "instance crashed", "instance", id, "partitions", had.size());
        return had;
    }

    /** Freezes the process (a long GC pause): nothing runs, timers and messages queue up. */
    public void pause() {
        paused = true;
    }

    /**
     * Wakes the process up. Work that queued up (timeouts, replies) runs first, then the
     * lease check: the window in which a process acts on a lease it no longer has.
     */
    public void resume() {
        paused = false;
        List<Runnable> work = new ArrayList<>(stashedWork);
        stashedWork.clear();
        work.forEach(Runnable::run);
        if (stashedTick != null) {
            Runnable t = stashedTick;
            stashedTick = null;
            t.run();
        }
    }

    private Timer later(long delay, Runnable r) {
        int inc = incarnation;
        return c.scheduler.schedule(delay, () -> {
            if (crashed || inc != incarnation) {
                return;
            }
            if (paused) {
                stashedWork.add(r);
                return;
            }
            r.run();
        });
    }

    // ---------------------------------------------------------------- leases

    private void tickLoop() {
        int inc = incarnation;
        c.scheduler.schedule(c.config.leaseTtl / 3, () -> {
            if (crashed || inc != incarnation) {
                return;
            }
            if (paused) {
                stashedTick = this::tick;
                return;
            }
            tick();
        });
    }

    /** Heartbeat, renew, hand off, acquire; then schedule the next tick. */
    void tick() {
        long now = c.scheduler.now();
        long ttl = c.config.leaseTtl;
        c.leases.heartbeat(id, session, now, ttl);
        for (int p : new ArrayList<>(owned.keySet())) {
            Lease l = c.leases.renew(p, session, owned.get(p).token(), now, ttl);
            if (l == null) {
                lostLeases++;
                drop(p, "lease lost");
            } else {
                owned.put(p, l);
            }
        }
        String[] plan = Hashing.assign(c.config.partitions, c.leases.liveMembers(now));
        for (int p = 0; p < c.config.partitions; p++) {
            String want = plan[p];
            if (id.equals(want)) {
                if (!owned.containsKey(p)) {
                    Lease l = c.leases.tryAcquire(p, session, now, ttl);
                    if (l != null) {
                        owned.put(p, l);
                        recover(p);
                    }
                }
            } else if (owned.containsKey(p)) {
                Lease l = owned.get(p);
                drop(p, "handed off to " + want);
                c.leases.release(p, session, l.token());
                handoffs++;
            }
        }
        tickLoop();
    }

    private void recover(int p) {
        // Fence first, read second: from here on the old owner cannot change what is read below.
        c.log.fence(p, owned.get(p).token());
        List<SagaRecord> open = c.log.open(p);
        c.event(null, "partition acquired", "instance", id, "partition", p, "token", owned.get(p).token(),
                "openSagas", open.size());
        for (SagaRecord r : open) {
            r.note(c.scheduler.now(), "partition " + p + " acquired by " + id + " (token " + owned.get(p).token()
                    + "): resuming");
            cache.put(r.sagaId, r);
            resumed++;
            // Spread the resends over 50 ms so a big partition does not arrive as one burst.
            long spread = c.rng.nextLong(Scheduler.ms(50) + 1);
            String sagaId = r.sagaId;
            timers.put(sagaId, later(spread, () -> resumeSaga(sagaId)));
        }
    }

    private void drop(int p, String why) {
        if (owned.remove(p) == null) {
            return;
        }
        List<String> gone = new ArrayList<>();
        cache.values().forEach(r -> {
            if (r.partition == p) {
                gone.add(r.sagaId);
            }
        });
        for (String s : gone) {
            cache.remove(s);
            Timer t = timers.remove(s);
            if (t != null) {
                t.cancel();
            }
        }
        c.event(null, "partition dropped", "instance", id, "partition", p, "why", why);
    }

    // ---------------------------------------------------------------- driving sagas

    /**
     * Picks up a saga the API just created in one of this instance's partitions.
     *
     * @param sagaId saga
     * @param p      partition
     */
    void kick(String sagaId, int p) {
        later(0, () -> {
            if (!owned.containsKey(p) || cache.containsKey(sagaId)) {
                return;
            }
            SagaRecord r = c.log.get(sagaId);
            if (r != null && !r.state.terminal()) {
                cache.put(sagaId, r);
                resumeSaga(sagaId);
            }
        });
    }

    private void resumeSaga(String sagaId) {
        SagaRecord r = cache.get(sagaId);
        if (r == null || r.state.terminal()) {
            return;
        }
        if (r.state == SagaState.NEW) {
            enter(r, SagaState.RESERVING, null, "started");
        } else {
            send(r);
        }
    }

    /**
     * A reply from a participant, routed here because this instance holds the partition's lease.
     *
     * @param m the reply
     */
    void onReply(Message m) {
        if (crashed) {
            return;
        }
        if (paused) {
            stashedWork.add(() -> handleReply(m));
            return;
        }
        handleReply(m);
    }

    private void handleReply(Message m) {
        SagaRecord r = cache.get(m.sagaId());
        if (r == null || !owned.containsKey(r.partition) || r.state.terminal() || r.commandId == null
                || !base(m.replyTo()).equals(r.commandId)) {
            staleReplies++;
            return;
        }
        Timer t = timers.remove(r.sagaId);
        if (t != null) {
            t.cancel();
        }
        switch (m.outcome()) {
            case UNAVAILABLE -> failedAttempt(r, m.reason());
            case OK -> succeeded(r, m.reason());
            case REJECTED -> rejected(r, m.reason());
            default -> throw new IllegalStateException();
        }
    }

    private static String base(String commandId) {
        int hash = commandId.indexOf('#');
        return hash < 0 ? commandId : commandId.substring(0, hash);
    }

    private void succeeded(SagaRecord r, String detail) {
        switch (r.state) {
            case RESERVING -> {
                OrderService.Order o = c.orders.get(r.order.orderId());
                if (o != null && o.cancelRequested()) {
                    enter(r, SagaState.COMPENSATING, "cancelled by customer before payment", detail);
                } else {
                    enter(r, SagaState.CHARGING, null, detail);
                }
            }
            case CHARGING -> enter(r, SagaState.SHIPPING, null, detail);
            case SHIPPING -> enter(r, SagaState.COMMITTING, null, detail);
            case COMMITTING -> enter(r, SagaState.COMPLETED, null, detail);
            case COMPENSATING -> enter(r, SagaState.COMPENSATED, r.reason, detail);
            default -> throw new IllegalStateException(r.state.name());
        }
    }

    private void rejected(SagaRecord r, String reason) {
        switch (r.state) {
            // Nothing was reserved: rejecting the order is the only compensation needed.
            case RESERVING -> enter(r, SagaState.COMPENSATED, reason, reason);
            case CHARGING -> enter(r, SagaState.COMPENSATING, reason, reason);
            default -> enter(r, SagaState.FAILED, r.state.step().label() + " refused after the pivot: " + reason,
                    reason);
        }
    }

    private void failedAttempt(SagaRecord r, String why) {
        if (r.state == SagaState.RESERVING && r.attempts >= c.config.maxReserveAttempts) {
            enter(r, SagaState.COMPENSATING, "no answer from inventory after " + r.attempts + " attempts", why);
            return;
        }
        long delay = c.config.retry.backoff(r.attempts, c.rng);
        r.note(c.scheduler.now(), why + "; retry in " + String.format(java.util.Locale.ROOT, "%.1f", delay / 1000.0)
                + " ms");
        String sagaId = r.sagaId;
        int attempt = r.attempts;
        SagaState state = r.state;
        timers.put(sagaId, later(delay, () -> {
            SagaRecord cur = cache.get(sagaId);
            if (cur != null && cur.attempts == attempt && cur.state == state && send(cur)) {
                retries++;
            }
        }));
    }

    private void timedOut(String sagaId, SagaState state, int attempt) {
        SagaRecord r = cache.get(sagaId);
        // After a pause a queued reply may have moved the saga on before its old timer runs.
        if (r == null || r.state != state || r.attempts != attempt) {
            return;
        }
        timers.remove(sagaId);
        timeouts++;
        failedAttempt(r, "timeout after " + c.config.stepTimeout.get(r.state.step()) / 1000 + " ms");
    }

    private void enter(SagaRecord r, SagaState next, String reason, String detail) {
        long now = c.scheduler.now();
        SagaRecord n = r.copy();
        n.state = next;
        n.attempts = 0;
        n.stepStartedAt = now;
        n.stuck = false;
        if (reason != null) {
            n.reason = reason;
        }
        n.commandId = next.step() == null ? null : n.sagaId + "/" + next.step().label();
        n.note(now, (detail == null ? "" : detail + " -> ") + next + (reason == null ? "" : " (" + reason + ")"));
        if (next.terminal()) {
            n.endedAt = now;
        }
        if (!write(n)) {
            return;
        }
        if (next.terminal()) {
            cache.remove(n.sagaId);
            Timer t = timers.remove(n.sagaId);
            if (t != null) {
                t.cancel();
            }
            if (next == SagaState.COMPLETED) {
                c.orders.approve(n.order.orderId());
            } else if (next == SagaState.COMPENSATED) {
                c.orders.reject(n.order.orderId(), n.reason);
            }
            c.terminal(n);
        } else {
            send(n);
        }
    }

    /** Sends the current step's command; false if the log refused the write, so nothing was sent. */
    private boolean send(SagaRecord r) {
        Step step = r.state.step();
        SagaRecord n = r.copy();
        n.attempts++;
        Lease lease = owned.get(n.partition);
        String commandId = c.config.reuseCommandId ? n.commandId : n.commandId + "#" + n.attempts;
        n.note(c.scheduler.now(), "attempt " + n.attempts + ": " + kindOf(step) + " -> " + step.participant()
                + " (" + id + ", token " + (lease == null ? "-" : lease.token()) + ")");
        if (!write(n)) {
            return false;
        }
        c.bus.publish(step.participant(), Message.command(commandId, kindOf(step), n.sagaId, n.partition, n.order));
        String sagaId = n.sagaId;
        SagaState state = n.state;
        int attempt = n.attempts;
        timers.put(sagaId, later(c.config.stepTimeout.get(step), () -> timedOut(sagaId, state, attempt)));
        return true;
    }

    private static Kind kindOf(Step s) {
        return switch (s) {
            case RESERVE -> Kind.RESERVE_INVENTORY;
            case CHARGE -> Kind.CHARGE_PAYMENT;
            case SHIP -> Kind.BOOK_SHIPPING;
            case COMMIT -> Kind.COMMIT_RESERVATION;
            case RELEASE -> Kind.RELEASE_INVENTORY;
        };
    }

    private boolean write(SagaRecord n) {
        Lease lease = owned.get(n.partition);
        if (lease == null) {
            return false;
        }
        n.writer = id;
        n.updatedAt = c.scheduler.now();
        try {
            c.log.write(n, lease.token());
        } catch (FencedException e) {
            fencedWrites++;
            c.event(n.sagaId, "write fenced", "instance", id, "detail", e.getMessage());
            drop(n.partition, "fenced");
            return false;
        }
        cache.put(n.sagaId, n);
        return true;
    }

    // ---------------------------------------------------------------- the sweeper

    private void sweepLoop() {
        int inc = incarnation;
        c.scheduler.schedule(c.config.sweepInterval, () -> {
            if (crashed || inc != incarnation) {
                return;
            }
            if (!paused) {
                sweep();
            }
            sweepLoop();
        });
    }

    /**
     * The stuck-saga sweeper: picks up open sagas of owned partitions that nobody is
     * driving (created while the partition had no owner, or whose timer was lost), and
     * flags sagas whose current step has run longer than {@code stuckAfter}, so they show
     * on a dashboard and page someone. It does not compensate after the pivot: a stuck
     * retriable step is a problem for a person, not for an automatic rollback.
     */
    void sweep() {
        long now = c.scheduler.now();
        for (int p : new ArrayList<>(owned.keySet())) {
            for (SagaRecord fromLog : c.log.open(p)) {
                SagaRecord r = cache.get(fromLog.sagaId);
                if (r == null) {
                    fromLog.note(now, "picked up by the sweeper of " + id);
                    cache.put(fromLog.sagaId, fromLog);
                    r = fromLog;
                }
                if (!r.stuck && now - r.stepStartedAt > c.config.stuckAfter) {
                    SagaRecord n = r.copy();
                    n.stuck = true;
                    n.note(now, "flagged STUCK by the sweeper: " + n.state + " for "
                            + (now - n.stepStartedAt) / 1_000_000 + " s, " + n.attempts + " attempts");
                    if (write(n)) {
                        stuckFlagged++;
                        c.event(n.sagaId, "saga stuck", "state", n.state.name(), "attempts", n.attempts);
                        r = n;
                    }
                }
                Timer t = timers.get(r.sagaId);
                if (t == null || !t.pending()) {
                    resumeSaga(r.sagaId);
                }
            }
        }
    }

    // ---------------------------------------------------------------- queries

    /** @return instance id */
    public String id() {
        return id;
    }

    /** @return the current session ({@code <id>/<start number>}), the lease holder name */
    public String session() {
        return session;
    }

    /** @return true after a crash until restarted */
    public boolean crashed() {
        return crashed;
    }

    /** @return true while paused */
    public boolean paused() {
        return paused;
    }

    /** @return partitions this instance believes it owns, with their leases */
    public Map<Integer, Lease> owned() {
        return owned;
    }

    /** @return sagas it is driving now */
    public int inFlight() {
        return cache.size();
    }

    /**
     * @param sagaId saga
     * @return this instance's in-memory view of the saga, or null
     */
    public SagaRecord cached(String sagaId) {
        return cache.get(sagaId);
    }

    /** @return sagas resumed after taking a partition */
    public long resumed() {
        return resumed;
    }

    /** @return commands sent again after a timeout or an "unavailable" */
    public long retries() {
        return retries;
    }

    /** @return step timeouts */
    public long timeouts() {
        return timeouts;
    }

    /** @return replies ignored (duplicate, late, or for a step already passed) */
    public long staleReplies() {
        return staleReplies;
    }

    /** @return partitions handed off to another instance */
    public long handoffs() {
        return handoffs;
    }

    /** @return leases that could not be renewed */
    public long lostLeases() {
        return lostLeases;
    }

    /** @return own writes refused by fencing */
    public long fencedWrites() {
        return fencedWrites;
    }

    /** @return sagas flagged stuck by this instance's sweeper */
    public long stuckFlagged() {
        return stuckFlagged;
    }
}
