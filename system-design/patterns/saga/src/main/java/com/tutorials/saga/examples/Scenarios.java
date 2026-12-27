package com.tutorials.saga.examples;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.core.Step;
import com.tutorials.saga.http.Json;
import com.tutorials.saga.http.Views;
import com.tutorials.saga.loadtest.SagaSimulation;
import com.tutorials.saga.orchestration.LeaseTable;
import com.tutorials.saga.orchestration.OrchestratorInstance;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.participants.InventoryService;
import com.tutorials.saga.participants.InventoryService.StockRead;
import com.tutorials.saga.participants.Participant;
import com.tutorials.saga.participants.ShippingService;
import com.tutorials.saga.system.ConsistencyReport;
import com.tutorials.saga.system.SagaSystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The worked examples. Each one builds a small saga system on a virtual clock, scripts a
 * situation, runs it and returns what happened as plain maps and lists. The same output
 * is printed by {@link #main} ({@code make run-all}) and stored in
 * {@code tests/regression/golden/<name>.json} ({@code make golden}), which the regression
 * tests compare on every run.
 *
 * <ol>
 *   <li>{@code orchestration_basics}: a completed saga, a declined card (compensated) and
 *       an out-of-stock order, with the message trail of the first.</li>
 *   <li>{@code faults_and_retries}: a duplicated command, a lost reply, "unavailable"
 *       answers, an outage on a retriable step, a reserve that is overtaken by its own
 *       compensation (tombstone) and a poison saga flagged stuck.</li>
 *   <li>{@code crash_and_rebalance}: an orchestrator crashes with sagas in flight; leases
 *       expire, partitions move, sagas resume from the log; the instance comes back; a
 *       paused (zombie) orchestrator is stopped by fencing, and what happens without it.</li>
 *   <li>{@code isolation}: the lost update and the dirty read a saga allows, and the
 *       countermeasures (commutative update, version check, semantic lock).</li>
 *   <li>{@code choreography}: the same orders without an orchestrator, and a lost event
 *       recovered by the tracker.</li>
 *   <li>{@code load_test}: the simulation table.</li>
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
        s.put("orchestration_basics", Scenarios::orchestrationBasics);
        s.put("faults_and_retries", Scenarios::faultsAndRetries);
        s.put("crash_and_rebalance", Scenarios::crashAndRebalance);
        s.put("isolation", Scenarios::isolation);
        s.put("choreography", Scenarios::choreography);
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

    // ------------------------------------------------------------------ helpers

    /**
     * @param instances  orchestrator instances
     * @param partitions partitions
     * @return a quiet, fixed-delay configuration (1.3 ms per hop; inventory 1 ms, payment 30 ms, shipping 10 ms)
     */
    static SagaConfig quiet(int instances, int partitions) {
        SagaConfig c = SagaConfig.defaults();
        c.instances = instances;
        c.partitions = partitions;
        c.delaySigma = 0;
        c.serviceSigma = 0;
        return c;
    }

    static OrderDetails order(String id, String sku, int qty, long amount, String card, String address) {
        return new OrderDetails(id, sku, qty, amount, card, address);
    }

    static Map<String, Object> view(SagaSystem sys, String sagaId) {
        Map<String, Object> v = Views.saga(sys, sys.saga(sagaId));
        v.remove("lastWriter");
        return v;
    }

    static String at(long micros) {
        return String.format(Locale.ROOT, "%.1f ms", micros / 1000.0);
    }

    static String label(Message m) {
        if (m.kind().name().equals(m.id().substring(m.id().indexOf('/') + 1))) {
            return "EVENT " + m.kind();
        }
        if (m.kind() == Kind.REPLY) {
            return "REPLY " + m.outcome() + " to " + m.replyTo() + (m.reason() == null ? "" : " (" + m.reason() + ")");
        }
        return m.kind() + " " + m.id();
    }

    static List<String> trail(MessageBus bus, String sagaId, Scheduler s) {
        List<String> out = new ArrayList<>();
        bus.listener((ev, topic, m, t) -> {
            if (m.sagaId().equals(sagaId) && !ev.equals("send")) {
                out.add(String.format(Locale.ROOT, "%8.1f ms  %-9s %-13s %s", t / 1000.0, ev, topic, label(m)));
            }
        });
        return out;
    }

    static Map<String, Object> counters(SagaSystem sys) {
        Map<String, Object> c = new LinkedHashMap<>();
        Map<String, Long> dups = new LinkedHashMap<>();
        for (Participant p : List.of(sys.inventory(), sys.payment(), sys.shipping())) {
            dups.put(p.name(), p.duplicatesSkipped());
        }
        c.put("duplicatesAnsweredFromInbox", dups);
        c.put("retries", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::retries).sum());
        c.put("timeouts", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::timeouts).sum());
        c.put("staleRepliesIgnored", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::staleReplies)
                .sum());
        c.put("busDelivered", sys.bus().delivered());
        c.put("busDropped", sys.bus().dropped());
        c.put("busDuplicated", sys.bus().duplicated());
        return c;
    }

    static Map<String, Object> consistency(SagaSystem sys) {
        return Views.consistency(sys.check());
    }

    // ------------------------------------------------------------------ 1. basics

    static Object orchestrationBasics() {
        SagaSystem sys = new SagaSystem(quiet(1, 4), null);
        sys.inventory().stock("sku-1", 100);
        sys.inventory().stock("sku-rare", 1);
        sys.start();
        List<String> trail = trail(sys.bus(), "saga-o-1", sys.scheduler());
        sys.startSaga(Mode.ORCHESTRATION, order("o-1", "sku-1", 2, 2_500, null, null));
        sys.startSaga(Mode.ORCHESTRATION, order("o-2", "sku-1", 1, 900, "tok_decline", null));
        sys.startSaga(Mode.ORCHESTRATION, order("o-3", "sku-rare", 2, 4_000, null, null));
        sys.scheduler().runFor(Scheduler.ms(2_000));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", "1 orchestrator, 4 partitions, quiet bus with 1.3 ms per hop; inventory 1 ms, payment 30 ms, "
                + "shipping 10 ms; sku-1: 100 units, sku-rare: 1 unit");
        out.put("sagas", List.of(view(sys, "saga-o-1"), view(sys, "saga-o-2"), view(sys, "saga-o-3")));
        out.put("messageTrailOfO1", trail);
        out.put("stock", sys.inventory().stockReport());
        out.put("deliveriesByKind", new TreeMap<>(sys.bus().deliveriesByKind()));
        out.put("consistency", consistency(sys));
        return out;
    }

    // ------------------------------------------------------------------ 2. faults

    static Object faultsAndRetries() {
        SagaSystem sys = new SagaSystem(quiet(1, 4), null);
        sys.inventory().stock("sku-1", 100);
        sys.start();
        MessageBus bus = sys.bus();
        // o-1: the reserve command is delivered twice, and the first reply to the charge is lost.
        bus.script(m -> m.kind() == Kind.RESERVE_INVENTORY && m.sagaId().equals("saga-o-1"),
                MessageBus.Action.DUPLICATE, 0, 1);
        bus.script(m -> m.kind() == Kind.REPLY && "saga-o-1/charge".equals(m.replyTo()), MessageBus.Action.DROP, 0, 1);
        // o-2: payment is unavailable twice.
        sys.payment().scriptUnavailable(m -> m.sagaId().equals("saga-o-2"), 2);
        // o-3: shipping (after the pivot) is unavailable four times.
        sys.shipping().scriptUnavailable(m -> m.sagaId().equals("saga-o-3"), 4);
        // o-4: every reserve command is held up 5 s on the bus, so the release overtakes it.
        bus.script(m -> m.kind() == Kind.RESERVE_INVENTORY && m.sagaId().equals("saga-o-4"),
                MessageBus.Action.DELAY, Scheduler.ms(5_000), 10);
        sys.startSaga(Mode.ORCHESTRATION, order("o-1", "sku-1", 1, 1_000, null, null));
        sys.startSaga(Mode.ORCHESTRATION, order("o-2", "sku-1", 1, 1_100, null, null));
        sys.startSaga(Mode.ORCHESTRATION, order("o-3", "sku-1", 1, 1_200, null, null));
        sys.startSaga(Mode.ORCHESTRATION, order("o-4", "sku-1", 1, 1_300, null, null));
        // o-5: an address shipping can never book.
        sys.startSaga(Mode.ORCHESTRATION, order("o-5", "sku-1", 1, 1_400, null, ShippingService.POISON_ADDRESS));
        sys.scheduler().runFor(Scheduler.ms(60_000));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", "1 orchestrator, quiet bus; timeouts reserve 300 ms, charge 1 s, ship 600 ms; back-off 100 ms "
                + "doubling to 5 s with equal jitter; 5 reserve attempts; sweeper every 5 s, stuck after 30 s; run 60 s");
        List<Object> sagas = new ArrayList<>();
        for (String id : List.of("o-1", "o-2", "o-3", "o-4", "o-5")) {
            sagas.add(view(sys, "saga-" + id));
        }
        out.put("sagas", sagas);
        Map<String, Object> c = counters(sys);
        c.put("tombstonesWritten", sys.inventory().tombstonesWritten());
        c.put("lateReservesRefused", sys.inventory().lateReservesRefused());
        c.put("stuckFlagged", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::stuckFlagged).sum());
        out.put("counters", c);
        out.put("stock", sys.inventory().stockReport());
        out.put("consistency", consistency(sys));
        Map<String, Object> storm = new LinkedHashMap<>();
        storm.put("setup", "200 sagas reach shipping together while it is down for 3 s; shipping calls after the "
                + "first 200 (the retries) counted per 10 ms window");
        storm.put("withoutJitter", retryStorm(false));
        storm.put("withEqualJitter", retryStorm(true));
        out.put("retryStorm", storm);
        return out;
    }

    /**
     * 200 sagas reach the shipping step together while shipping is down for 3 s.
     *
     * @param jitter whether back-off uses equal jitter
     * @return the busiest 10 ms of shipping calls, how many 10 ms windows saw calls, and
     *         when the last saga completed
     */
    public static Map<String, Object> retryStorm(boolean jitter) {
        SagaConfig c = quiet(1, 4);
        c.retry = com.tutorials.saga.core.RetryPolicy.DEFAULT.withJitter(jitter);
        c.shippingOutageFrom = 0;
        c.shippingOutageTo = Scheduler.ms(3_000);
        c.trace = false;
        SagaSystem sys = new SagaSystem(c, null);
        sys.inventory().stock("sku-1", 1_000);
        sys.start();
        Map<Long, Integer> perWindow = new TreeMap<>();
        sys.bus().listener((ev, to, m, t) -> {
            if (ev.equals("deliver") && m.kind() == Kind.BOOK_SHIPPING && t > Scheduler.ms(100)) {
                perWindow.merge(t / 10_000, 1, Integer::sum);
            }
        });
        for (int i = 0; i < 200; i++) {
            sys.startSaga(Mode.ORCHESTRATION, order("o-" + i, "sku-1", 1, 1_000, null, null));
        }
        sys.scheduler().runFor(Scheduler.ms(20_000));
        double lastEnd = 0;
        for (SagaRecord r : sys.allSagas()) {
            lastEnd = Math.max(lastEnd, Views.ms(r.durationMicros()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("completed", sys.check().completed());
        out.put("shippingCalls", perWindow.values().stream().mapToInt(x -> x).sum());
        out.put("busiest10msWindow", perWindow.values().stream().mapToInt(x -> x).max().orElse(0));
        out.put("windowsWithCalls", perWindow.size());
        out.put("lastSagaDoneMs", lastEnd);
        return out;
    }

    // ------------------------------------------------------------------ 3. crash

    static Map<String, List<Integer>> byInstance(SagaSystem sys) {
        Map<String, List<Integer>> out = new TreeMap<>();
        for (OrchestratorInstance i : sys.cluster().instances()) {
            out.put(i.id(), new ArrayList<>());
        }
        sys.cluster().ownership().forEach((p, owner) -> out.computeIfAbsent(owner, k -> new ArrayList<>()).add(p));
        return out;
    }

    static List<Long> tokens(SagaSystem sys) {
        List<Long> out = new ArrayList<>();
        for (int p = 0; p < sys.config().partitions; p++) {
            LeaseTable.Lease l = sys.cluster().leases().current(p, sys.scheduler().now());
            out.add(l == null ? 0 : l.token());
        }
        return out;
    }

    static Object crashAndRebalance() {
        SagaConfig cfg = quiet(4, 16);
        cfg.paymentService = Scheduler.ms(1_500);
        cfg.stepTimeout.put(Step.CHARGE, Scheduler.ms(3_000));
        SagaSystem sys = new SagaSystem(cfg, null);
        sys.inventory().stock("sku-1", 1_000);
        sys.start();
        Scheduler s = sys.scheduler();
        s.runUntil(Scheduler.ms(1_000));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", "4 orchestrators, 16 partitions, lease 2 s renewed every 667 ms; payment takes 1.5 s (charge "
                + "timeout 3 s) so sagas are in flight; 40 orders from t = 1.0 s; orch-2 crashes at t = 2.0 s and restarts at t = 8.0 s");
        out.put("ownershipBefore", byInstance(sys));
        out.put("tokensBefore", tokens(sys));
        for (int i = 1; i <= 40; i++) {
            OrderDetails o = order("o-" + i, "sku-1", 1, 1_000 + i, null, null);
            s.at(Scheduler.ms(1_000 + 10 * i), () -> sys.startSaga(Mode.ORCHESTRATION, o));
        }
        s.runUntil(Scheduler.ms(2_000));
        List<Integer> had = sys.cluster().crash("orch-2");
        int inFlight = 0;
        for (int p : had) {
            inFlight += sys.log().open(p).size();
        }
        Map<String, Object> crash = new LinkedHashMap<>();
        crash.put("atMs", 2_000);
        crash.put("partitionsAbandoned", had);
        crash.put("sagasInFlightThere", inFlight);
        long takeover = -1;
        while (s.now() < Scheduler.ms(8_000)) {
            s.runFor(Scheduler.ms(10));
            if (!sys.cluster().ownership().containsValue("-")) {
                takeover = s.now() - Scheduler.ms(2_000);
                break;
            }
        }
        crash.put("everyPartitionOwnedAgainAfterMs", takeover / 1000);
        crash.put("ownershipAfter", byInstance(sys));
        crash.put("tokensAfter", tokens(sys));
        out.put("crash", crash);
        s.runUntil(Scheduler.ms(8_000));
        Map<String, Object> mid = new LinkedHashMap<>();
        int completed = 0;
        double slowest = 0;
        double slowestElsewhere = 0;
        for (int i = 1; i <= 40; i++) {
            SagaRecord r = sys.saga("saga-o-" + i);
            if (r.state == SagaState.COMPLETED) {
                completed++;
            }
            double ms = Views.ms(r.durationMicros());
            if (had.contains(r.partition)) {
                slowest = Math.max(slowest, ms);
            } else {
                slowestElsewhere = Math.max(slowestElsewhere, ms);
            }
        }
        mid.put("completedOf40", completed);
        mid.put("slowestSagaInAbandonedPartitionsMs", slowest);
        mid.put("slowestSagaElsewhereMs", slowestElsewhere);
        mid.put("resumedFromLog", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::resumed).sum());
        mid.put("repliesLostWhileUnowned", sys.cluster().orphanReplies());
        mid.put("duplicatesAnsweredFromInbox", sys.inventory().duplicatesSkipped() + sys.payment().duplicatesSkipped()
                + sys.shipping().duplicatesSkipped());
        SagaRecord example = null;
        for (int i = 1; i <= 40 && example == null; i++) {
            SagaRecord r = sys.saga("saga-o-" + i);
            if (had.contains(r.partition) && r.history.stream().anyMatch(h -> h.contains("resuming"))) {
                example = r;
            }
        }
        mid.put("exampleResumedSaga", example == null ? null : view(sys, example.sagaId));
        out.put("afterTakeover", mid);
        sys.cluster().restart("orch-2");
        s.runUntil(Scheduler.ms(12_000));
        Map<String, Object> back = new LinkedHashMap<>();
        back.put("atMs", 8_000);
        back.put("ownershipAfterRestart", byInstance(sys));
        back.put("tokensAfterRestart", tokens(sys));
        back.put("handoffs", sys.cluster().instances().stream().mapToLong(OrchestratorInstance::handoffs).sum());
        out.put("restart", back);
        out.put("consistency", consistency(sys));
        out.put("assignment", assignment());
        out.put("zombieWithFencing", zombie(true));
        out.put("zombieWithoutFencing", zombie(false));
        return out;
    }

    /** Plain rendezvous versus bounded-load rendezvous: partitions per instance and moves. */
    static Map<String, Object> assignment() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> four = List.of("orch-1", "orch-2", "orch-3", "orch-4");
        List<String> three = List.of("orch-1", "orch-3", "orch-4");
        for (int parts : new int[] {16, 32, 256}) {
            Map<String, Object> row = new LinkedHashMap<>();
            Map<String, Integer> plain = new TreeMap<>();
            for (int p = 0; p < parts; p++) {
                plain.merge(Hashing.rendezvous(p, four), 1, Integer::sum);
            }
            String[] b4 = Hashing.assign(parts, four);
            String[] b3 = Hashing.assign(parts, three);
            Map<String, Integer> bounded = new TreeMap<>();
            int moved = 0;
            int movedPlain = 0;
            for (int p = 0; p < parts; p++) {
                bounded.merge(b4[p], 1, Integer::sum);
                if (!b4[p].equals(b3[p])) {
                    moved++;
                }
                if (!Hashing.rendezvous(p, four).equals(Hashing.rendezvous(p, three))) {
                    movedPlain++;
                }
            }
            row.put("plainRendezvous", new ArrayList<>(plain.values()));
            row.put("boundedLoad", new ArrayList<>(bounded.values()));
            row.put("movedWhenOrch2LeavesPlain", movedPlain);
            row.put("movedWhenOrch2LeavesBounded", moved);
            out.put(parts + " partitions", row);
        }
        return out;
    }

    /**
     * A paused orchestrator wakes up after its lease has passed to another instance and acts
     * on its stale view of a saga.
     *
     * @param fencing whether the saga log checks fencing tokens
     * @return what happened
     */
    public static Map<String, Object> zombie(boolean fencing) {
        SagaConfig cfg = quiet(2, 4);
        cfg.fencing = fencing;
        cfg.maxReserveAttempts = 2;
        List<String> rejected = new ArrayList<>();
        SagaSystem sys = new SagaSystem(cfg, line -> {
            if (line.contains("write fenced")) {
                rejected.add(Json.parseObject(line).get("detail").toString());
            }
        });
        sys.inventory().stock("sku-1", 10);
        sys.start();
        Scheduler s = sys.scheduler();
        s.runUntil(Scheduler.ms(100));
        String orderId = null;
        for (int i = 1; orderId == null; i++) {
            int p = Hashing.partition("z-" + i, cfg.partitions);
            if (sys.cluster().liveOwner(p).id().equals("orch-1")) {
                orderId = "z-" + i;
            }
        }
        String sagaId = "saga-" + orderId;
        sys.bus().script(m -> m.kind() == Kind.REPLY && (sagaId + "/reserve").equals(m.replyTo()),
                MessageBus.Action.DROP, 0, 2);
        sys.startSaga(Mode.ORCHESTRATION, order(orderId, "sku-1", 1, 5_000, null, null));
        OrchestratorInstance one = sys.cluster().instance("orch-1");
        while (one.cached(sagaId) == null || one.cached(sagaId).attempts < 2) {
            s.runNext();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fencing", fencing);
        out.put("order", orderId);
        out.put("pausedAt", at(s.now()));
        out.put("orch1Token", one.owned().get(sys.saga(sagaId).partition).token());
        one.pause();
        long guard = s.now() + Scheduler.ms(30_000);
        while (sys.saga(sagaId).state != SagaState.SHIPPING && s.now() < guard) {
            s.runNext();
        }
        out.put("takenOverBy", sys.cluster().liveOwner(sys.saga(sagaId).partition).id());
        out.put("newToken", sys.saga(sagaId).token);
        out.put("stateWhenOrch1Wakes", sys.saga(sagaId).state.name());
        out.put("resumedAt", at(s.now()));
        one.resume();
        s.runFor(Scheduler.ms(10_000));
        out.put("fencedWrites", sys.log().fencedWrites());
        out.put("rejected", rejected);
        Map<String, Object> v = view(sys, sagaId);
        out.put("finalState", v.get("state"));
        out.put("effects", v.get("effects"));
        out.put("orderStatus", ((Map<?, ?>) v.get("order")).get("status"));
        out.put("consistent", v.get("consistent"));
        out.put("problem", v.get("problem"));
        out.put("history", v.get("history"));
        return out;
    }

    // ------------------------------------------------------------------ 4. isolation

    static Object isolation() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lostUpdate", lostUpdate());
        out.put("dirtyRead", dirtyRead());
        return out;
    }

    public static Map<String, Object> lostUpdate() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String style : List.of("blind read-modify-write", "versioned write", "conditional reserve")) {
            SagaConfig cfg = quiet(1, 1);
            InventoryService inv = new InventoryService(new Scheduler(), new MessageBus(new Scheduler(), cfg,
                    new SplittableRandom(1)), cfg, new SplittableRandom(1));
            inv.stock("last-unit", 1);
            List<String> steps = new ArrayList<>();
            int sold = 0;
            if (style.equals("conditional reserve")) {
                for (String saga : List.of("A", "B")) {
                    var r = inv.reserve("saga-" + saga, "last-unit", 1);
                    steps.add(saga + ": reserve 1 if available -> " + r.outcome() + " (" + r.reason() + ")");
                    if (r.outcome() == com.tutorials.saga.bus.Outcome.OK) {
                        sold++;
                    }
                }
            } else {
                boolean versioned = style.equals("versioned write");
                StockRead a = inv.read("last-unit");
                steps.add("A: read available " + a.available() + " (version " + a.version() + ")");
                StockRead b = inv.read("last-unit");
                steps.add("B: read available " + b.available() + " (version " + b.version() + ")");
                for (Object[] w : new Object[][] {{"A", a}, {"B", b}}) {
                    StockRead r = (StockRead) w[1];
                    boolean ok = inv.write("last-unit", r.available() - 1, versioned ? r.version() : -1);
                    steps.add(w[0] + ": write available " + (r.available() - 1)
                            + (versioned ? " if version is " + r.version() : "") + " -> " + (ok ? "written" : "refused"));
                    if (ok) {
                        sold++;
                    } else {
                        StockRead again = inv.read("last-unit");
                        steps.add(w[0] + ": read again, available " + again.available() + " -> out of stock");
                    }
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("steps", steps);
            row.put("unitsSold", sold);
            row.put("availableAfter", inv.available("last-unit"));
            row.put("oversold", sold - 1 > 0 ? sold - 1 : 0);
            out.put(style, row);
        }
        return out;
    }

    public static Map<String, Object> dirtyRead() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (boolean lock : new boolean[] {true, false}) {
            SagaConfig cfg = quiet(1, 4);
            cfg.semanticLock = lock;
            cfg.paymentService = Scheduler.ms(1_000);
            SagaSystem sys = new SagaSystem(cfg, null);
            sys.inventory().stock("sku-1", 10);
            sys.start();
            List<String[]> cases = lock
                    ? List.<String[]>of(new String[] {"c-1", "0"}, new String[] {"c-2", "500"})
                    : List.<String[]>of(new String[] {"c-3", "500"});
            for (String[] c : cases) {
                SagaRecord r = sys.startSaga(Mode.ORCHESTRATION, order(c[0], "sku-1", 1, 3_000, null, null));
                sys.scheduler().runFor(Scheduler.ms(Long.parseLong(c[1])));
                String stateAtCancel = sys.saga(r.sagaId).state.name();
                SagaSystem.CancelResult result = sys.cancel(c[0]);
                sys.scheduler().runFor(Scheduler.ms(5_000));
                Map<String, Object> v = view(sys, r.sagaId);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("semanticLock", lock);
                row.put("cancelAfterMs", Long.parseLong(c[1]));
                row.put("sagaStateAtCancel", stateAtCancel);
                row.put("cancelResult", result.name());
                row.put("finalState", v.get("state"));
                row.put("reason", v.get("reason"));
                row.put("orderStatus", ((Map<?, ?>) v.get("order")).get("status"));
                row.put("effects", v.get("effects"));
                row.put("consistent", v.get("consistent"));
                row.put("problem", v.get("problem"));
                out.put(c[0], row);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 5. choreography

    static Object choreography() {
        SagaSystem sys = new SagaSystem(quiet(1, 4), null);
        sys.inventory().stock("sku-1", 100);
        sys.inventory().stock("sku-rare", 1);
        sys.start();
        List<String> trail = trail(sys.bus(), "saga-o-1", sys.scheduler());
        // o-4: shipping's copy of PAYMENT_CHARGED is lost; the tracker notices and re-publishes.
        sys.bus().script(m -> m.kind() == Kind.PAYMENT_CHARGED && m.sagaId().equals("saga-o-4"),
                MessageBus.Action.DROP, 0, 1);
        sys.startSaga(Mode.CHOREOGRAPHY, order("o-1", "sku-1", 2, 2_500, null, null));
        sys.startSaga(Mode.CHOREOGRAPHY, order("o-2", "sku-1", 1, 900, "tok_decline", null));
        sys.startSaga(Mode.CHOREOGRAPHY, order("o-3", "sku-rare", 2, 4_000, null, null));
        sys.startSaga(Mode.CHOREOGRAPHY, order("o-4", "sku-1", 1, 1_500, null, null));
        sys.scheduler().runFor(Scheduler.ms(3_000));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", "same bus, services and orders as orchestration_basics, plus o-4 whose PAYMENT_CHARGED "
                + "copy to shipping is lost");
        List<Object> sagas = new ArrayList<>();
        for (String id : List.of("o-1", "o-2", "o-3", "o-4")) {
            sagas.add(view(sys, "saga-" + id));
        }
        out.put("sagas", sagas);
        out.put("messageTrailOfO1", trail);
        out.put("deliveriesByKind", new TreeMap<>(sys.bus().deliveriesByKind()));
        out.put("republishedByTracker", sys.tracker().republished());
        out.put("staleEventsIgnored", sys.tracker().staleEvents());
        Map<String, Object> cmp = new LinkedHashMap<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> orch = (List<Map<String, Object>>) ((Map<String, Object>) orchestrationBasics())
                .get("sagas");
        for (int i = 0; i < 3; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("orchestrationMessages", orch.get(i).get("messages"));
            row.put("choreographyMessages", ((Map<?, ?>) sagas.get(i)).get("messages"));
            row.put("orchestrationMs", orch.get(i).get("durationMs"));
            row.put("choreographyMs", ((Map<?, ?>) sagas.get(i)).get("durationMs"));
            cmp.put("o-" + (i + 1), row);
        }
        out.put("comparedWithOrchestration", cmp);
        out.put("consistency", consistency(sys));
        return out;
    }

    // ------------------------------------------------------------------ 6. load test

    static Object loadTest() {
        SagaSimulation.Workload w = SagaSimulation.Workload.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> wl = new LinkedHashMap<>();
        wl.put("ratePerSec", w.ratePerSec());
        wl.put("durationMs", w.durationMs());
        wl.put("drainMs", w.drainMs());
        wl.put("partitions", w.partitions());
        wl.put("instances", w.instances());
        wl.put("crashAtMs", w.crashAtMs());
        wl.put("restartAtMs", w.restartAtMs());
        out.put("workload", wl);
        List<Object> rows = new ArrayList<>();
        for (SagaSimulation.Result r : cachedResults()) {
            rows.add(row(r));
        }
        out.put("results", rows);
        return out;
    }

    private static List<SagaSimulation.Result> cache;

    /** @return the simulation results, computed once per JVM (they take a few seconds) */
    public static synchronized List<SagaSimulation.Result> cachedResults() {
        if (cache == null) {
            cache = SagaSimulation.runAll();
        }
        return cache;
    }

    static Map<String, Object> row(SagaSimulation.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean orchestrated = !r.config().startsWith("choreography");
        m.put("config", r.config());
        m.put("sagas", r.sagas());
        m.put("completed", r.completed());
        m.put("compensated", r.compensated());
        m.put("stuck", r.stuck());
        m.put("inconsistent", r.inconsistent());
        m.put("p50Ms", r.p50Ms());
        m.put("p95Ms", r.p95Ms());
        m.put("p99Ms", r.p99Ms());
        m.put("maxMs", r.maxMs());
        m.put("messagesPerSaga", r.messagesPerSaga());
        m.put("retries", r.retries());
        m.put("timeouts", orchestrated ? r.timeouts() : null);
        m.put("duplicatesSkipped", r.duplicatesSkipped());
        m.put("dropped", r.dropped());
        m.put("duplicated", r.duplicated());
        m.put("resumed", orchestrated ? r.resumed() : null);
        m.put("orphanReplies", orchestrated ? r.orphanReplies() : null);
        m.put("fencedWrites", orchestrated ? r.fencedWrites() : null);
        m.put("takeoverMs", orchestrated ? r.takeoverMs() : null);
        m.put("partitionsBefore", orchestrated ? r.partitionsBefore() : null);
        m.put("partitionsAfterCrash", orchestrated ? r.partitionsAfter() : null);
        m.put("partitionsAfterRestart", orchestrated ? r.partitionsRestored() : null);
        m.put("outOfStock", r.outOfStock());
        m.put("declined", r.declined());
        m.put("stuckFlagged", r.stuckFlagged());
        m.put("doubleCharges", r.doubleCharges());
        m.put("stockImbalance", r.stockImbalance());
        return m;
    }

    /**
     * @param sys a system
     * @return its consistency report
     */
    public static ConsistencyReport report(SagaSystem sys) {
        return sys.check();
    }
}
