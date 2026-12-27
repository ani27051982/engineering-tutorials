package com.tutorials.architectures.sim;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReservationState;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.Prepared;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.SagaRun;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.modules.orders.TransactionalOrders;
import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.shared.DependencyException.Kind;
import com.tutorials.architectures.support.Zipf;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * A Black Friday traffic spike on a virtual clock, against the same shop deployed three ways:
 * the modular monolith (N replicas of one process over one database), the same monolith with a
 * bulkhead around checkout, and the microservices (gateway, five services, five databases).
 *
 * <p>Simulated time decides when things happen and whether a call timed out or was refused
 * (cores, worker threads, connections, row locks and the network are queues); the REAL module
 * code decides what happens: every catalog read, cart add and checkout step calls the same
 * module code the HTTP servers run, at the simulated instant its reply arrives. A failed RPC is
 * injected through {@link Links} so the real saga code sees exactly the exception it would
 * see over HTTP. At the end the real databases are checked: every confirmed order has its
 * payment kept and its stock sold, and nothing else holds stock or money.
 *
 * @author Animesh Kumar Dubey
 */
public final class Simulation {

    /** How the shop is deployed. */
    public enum Architecture {
        /** N replicas of the modular monolith over one database. */
        MONOLITH("monolith"),
        /** The same, with a bulkhead: at most a few threads per replica may wait in checkout. */
        MONOLITH_BULKHEAD("monolith + bulkhead"),
        /** Gateway plus five services, each with its own database. */
        MICROSERVICES("microservices");

        private final String label;

        Architecture(String label) {
            this.label = label;
        }

        /** @return the name used in tables */
        public String label() {
            return label;
        }
    }

    /**
     * The traffic: a base rate, a ramp up to the peak, the peak, and back to the base rate.
     *
     * @param name      label
     * @param duration  arrivals stop after this (microseconds)
     * @param rampStart the ramp begins
     * @param peakStart the peak rate is reached
     * @param peakEnd   the peak ends (back to the base rate at once)
     * @param baseRps   requests per second outside the spike
     * @param peakRps   requests per second at the peak
     * @param slowStart the payment provider becomes slow (or -1)
     * @param slowEnd   it recovers
     */
    public record Scenario(String name, long duration, long rampStart, long peakStart, long peakEnd, double baseRps,
                           double peakRps, long slowStart, long slowEnd) {

        /** @return Black Friday: 1,000 req/s, a 10 s ramp to 6,000 req/s, 10 s at the peak, back to 1,000 */
        public static Scenario spike() {
            return new Scenario("spike", 30 * S, 5 * S, 15 * S, 25 * S, 1_000, 6_000, -1, -1);
        }

        /** @return the same spike while the payment provider is slow from 16 s to 22 s (at the peak) */
        public static Scenario spikeSlowPayments() {
            return new Scenario("spike + slow payment provider", 30 * S, 5 * S, 15 * S, 25 * S, 1_000, 6_000,
                    16 * S, 22 * S);
        }

        boolean slowAt(long t) {
            return slowStart >= 0 && t >= slowStart && t < slowEnd;
        }

        double rpsAt(long t) {
            if (t < rampStart || t >= peakEnd) {
                return baseRps;
            }
            if (t >= peakStart) {
                return peakRps;
            }
            return baseRps + (peakRps - baseRps) * (t - rampStart) / (double) (peakStart - rampStart);
        }
    }

    /**
     * One run.
     *
     * @param architecture the deployment
     * @param scenario     the traffic
     * @param seed         random seed (arrivals, SKUs, latencies)
     * @param cost         the cost model
     */
    public record Config(Architecture architecture, Scenario scenario, long seed, CostModel cost) {

        /**
         * @param a the deployment
         * @param s the traffic
         * @return the config with the lesson's seed and costs
         */
        public static Config of(Architecture a, Scenario s) {
            return new Config(a, s, 42, CostModel.standard());
        }
    }

    static final long S = 1_000_000;
    static final long MS = 1_000;
    /** Share of requests that are product reads, cart adds, checkouts. */
    static final double READS = 0.80;
    static final double CARTS = 0.12;
    static final int SKUS = 200;
    static final int STOCK = 100_000;
    static final double DECLINED = 0.02;
    /** The read SLO the blast radius is measured against. */
    static final long READ_SLO = 200 * MS;
    static final long READ_EDGE_TIMEOUT = 1 * S;
    static final long CHECKOUT_EDGE_TIMEOUT = 3 * S;
    static final long AUTOSCALE_EVERY = 1 * S;
    static final double AUTOSCALE_TARGET = 0.6;
    static final long PROVISION_DELAY = 3 * S;
    static final long DRAIN = 10 * S;
    /** Checkout permits per monolith replica in the bulkhead configuration (of 200 threads). */
    static final int BULKHEAD = 48;

    private Simulation() {
    }

    /**
     * Runs one configuration.
     *
     * @param config what to run
     * @return the measurements
     */
    public static SimResult run(Config config) {
        return new Run(config).execute();
    }

    /**
     * Runs every architecture under both scenarios (the load test's table).
     *
     * @return six results, scenario by scenario
     */
    public static List<SimResult> all() {
        List<SimResult> out = new ArrayList<>();
        for (Scenario s : List.of(Scenario.spike(), Scenario.spikeSlowPayments())) {
            for (Architecture a : Architecture.values()) {
                out.add(run(Config.of(a, s)));
            }
        }
        return out;
    }

    /**
     * The load test's golden file: the workload, one row per run and each run's timeline.
     *
     * @param results the runs
     * @return a JSON-ready map
     */
    public static Map<String, Object> toGolden(List<SimResult> results) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        Map<String, Object> w = new java.util.LinkedHashMap<>();
        Scenario s = Scenario.spikeSlowPayments();
        w.put("base_rps", (long) s.baseRps());
        w.put("peak_rps", (long) s.peakRps());
        w.put("ramp_s", List.of(s.rampStart() / S, s.peakStart() / S));
        w.put("peak_s", List.of(s.peakStart() / S, s.peakEnd() / S));
        w.put("duration_s", s.duration() / S);
        w.put("slow_payment_provider_s", List.of(s.slowStart() / S, s.slowEnd() / S));
        w.put("mix_pct", List.of(Math.round(READS * 100), Math.round(CARTS * 100),
                Math.round((1 - READS - CARTS) * 100)));
        w.put("skus", SKUS);
        w.put("bulkhead_permits", BULKHEAD);
        w.put("seed", 42);
        m.put("workload", w);
        List<Object> rows = new ArrayList<>();
        Map<String, Object> timelines = new java.util.LinkedHashMap<>();
        for (SimResult r : results) {
            rows.add(r.toGolden());
            List<Object> points = new ArrayList<>();
            for (SimResult.Point p : r.timeline()) {
                points.add(List.of(p.second(), p.appCores(), p.readBadPct(), p.checkoutOkPct()));
            }
            timelines.put(r.architecture() + " | " + r.scenario(), points);
        }
        m.put("results", rows);
        m.put("timelines", timelines);
        return m;
    }

    /** A growable list of latencies with exact nearest-rank quantiles. */
    static final class Latencies {
        private long[] v = new long[1024];
        private int n;

        void add(long x) {
            if (n == v.length) {
                v = Arrays.copyOf(v, n * 2);
            }
            v[n++] = x;
        }

        int size() {
            return n;
        }

        double quantileMs(double q) {
            if (n == 0) {
                return 0;
            }
            long[] s = Arrays.copyOf(v, n);
            Arrays.sort(s);
            int idx = (int) Math.ceil(q * n) - 1;
            return round1(s[Math.max(0, Math.min(n - 1, idx))] / 1000.0);
        }
    }

    static double round1(double x) {
        return Math.round(x * 10.0) / 10.0;
    }

    /** Per-second counters for the timeline. */
    static final class Second {
        long reads;
        long readsBad;
        long checkouts;
        long checkoutsOk;
        int appCores;
    }

    /** The state of one run. */
    private static final class Run {
        final Config cfg;
        final CostModel c;
        final Scenario sc;
        final Engine engine = new Engine();
        final Random rnd;
        final Zipf zipf;
        final Links links = new Links();
        final SimPaymentProvider psp = new SimPaymentProvider();
        final boolean micro;
        final boolean bulkhead;

        // the real modules
        CatalogApi catalog;
        CartApi cart;
        InventoryApi inventory;
        PaymentsApi payments;
        TransactionalOrders monoOrders;
        SagaOrders saga;

        // the deployment
        final List<Unit> units = new ArrayList<>();
        final List<Unit.Db> dbs = new ArrayList<>();
        Unit mono;
        Unit gateway;
        Unit catalogU;
        Unit cartU;
        Unit inventoryU;
        Unit paymentsU;
        Unit ordersU;
        final Map<String, Pool> rowLocks = new HashMap<>();

        // measurements
        final Latencies checkoutLat = new Latencies();
        final Latencies readLat = new Latencies();
        final Latencies lockWait = new Latencies();
        final Map<Integer, Second> seconds = new HashMap<>();
        long requests;
        long checkouts;
        long confirmed;
        long declined;
        long failedCheckouts;
        long reads;
        long readFailed;
        long readsInSlow;
        long readsBadInSlow;
        long cartFailed;
        long hops;
        long compensations;
        long retries;
        long rpcTimeouts;
        long refused;
        long lateConfirmed;
        long users;
        int peakAppCores;
        int peakProcesses;
        double peakMemory;
        double coreSeconds;

        Run(Config cfg) {
            this.cfg = cfg;
            this.c = cfg.cost();
            this.sc = cfg.scenario();
            this.rnd = new Random(cfg.seed());
            this.zipf = new Zipf(SKUS, 1.0, new Random(cfg.seed() * 31 + 7));
            this.micro = cfg.architecture() == Architecture.MICROSERVICES;
            this.bulkhead = cfg.architecture() == Architecture.MONOLITH_BULKHEAD;
            if (micro) {
                buildMicroservices();
            } else {
                buildMonolith();
            }
        }

        // ---------------------------------------------------------------- deployments

        void buildMonolith() {
            Database db = new Database("shop-db");
            catalog = Catalog.create(db.claimSchema(Catalog.MODULE, Catalog.MODULE));
            cart = Carts.create(db.claimSchema(Carts.MODULE, Carts.MODULE), catalog);
            inventory = Inventory.create(db.claimSchema(Inventory.MODULE, Inventory.MODULE));
            payments = Payments.create(db.claimSchema(Payments.MODULE, Payments.MODULE), psp);
            monoOrders = Orders.transactional(db.claimSchema(Orders.MODULE, Orders.MODULE), catalog, cart, inventory,
                    payments);
            Seed.apply(catalog, inventory, SKUS, STOCK);
            Capacity.UnitSpec u = Capacity.specs(cfg.architecture()).get(0);
            Unit.Db shared = new Unit.Db(engine, u.db(), u.dbCores(), 500);
            dbs.add(shared);
            mono = new Unit(engine, u.name(), u.cores(), u.threads(), u.queue(), u.conns(), u.memoryGb(), shared,
                    u.min(), 20, bulkhead ? BULKHEAD : 0);
            units.add(mono);
        }

        void buildMicroservices() {
            Database catDb = new Database("catalog-db");
            Database cartDb = new Database("cart-db");
            Database invDb = new Database("inventory-db");
            Database payDb = new Database("payments-db");
            Database ordDb = new Database("orders-db");
            catalog = Catalog.create(catDb.claimSchema(Catalog.MODULE, Catalog.MODULE));
            inventory = Inventory.create(invDb.claimSchema(Inventory.MODULE, Inventory.MODULE));
            payments = Payments.create(payDb.claimSchema(Payments.MODULE, Payments.MODULE), psp);
            cart = Carts.create(cartDb.claimSchema(Carts.MODULE, Carts.MODULE),
                    links.wrap("catalog", CatalogApi.class, catalog));
            saga = Orders.saga(ordDb.claimSchema(Orders.MODULE, Orders.MODULE),
                    links.wrap("catalog", CatalogApi.class, catalog),
                    links.wrap("cart", CartApi.class, cart),
                    links.wrap("inventory", InventoryApi.class, inventory),
                    links.wrap("payments", PaymentsApi.class, payments),
                    SagaOptions.defaults(), engine::now);
            Seed.apply(catalog, inventory, SKUS, STOCK);
            Map<String, Unit> byName = new HashMap<>();
            for (Capacity.UnitSpec u : Capacity.specs(Architecture.MICROSERVICES)) {
                Unit.Db d = null;
                if (u.db() != null) {
                    d = new Unit.Db(engine, u.db(), u.dbCores(), 200);
                    dbs.add(d);
                }
                Unit unit = new Unit(engine, u.name(), u.cores(), u.threads(), u.queue(), u.conns(), u.memoryGb(), d,
                        u.min(), 20, 0);
                units.add(unit);
                byName.put(u.name(), unit);
            }
            // The gateway is an asynchronous proxy (like Envoy or NGINX): thousands of requests in
            // flight cost it memory, not threads, so only its CPU is modelled. The gateway that
            // `make run` starts is not like that: it has 32 blocking threads for every route, so
            // it would need the same bulkhead as the monolith.
            gateway = byName.get("gateway");
            catalogU = byName.get("catalog");
            cartU = byName.get("cart");
            inventoryU = byName.get("inventory");
            paymentsU = byName.get("payments");
            ordersU = byName.get("orders");
        }

        // ---------------------------------------------------------------- resources

        void cpu(Unit.Instance in, long us, Runnable next) {
            in.cores.acquire(() -> engine.after(us, () -> {
                in.cores.release();
                next.run();
            }));
        }

        void db(Unit.Instance in, long us, Runnable next) {
            Unit.Db d = in.unit.db;
            in.conns.acquire(() -> d.cores.acquire(() -> engine.after(us, () -> {
                d.cores.release();
                in.conns.release();
                next.run();
            })));
        }

        /** A statement that also holds the row locks of the given SKUs (taken in SKU order). */
        void dbLocked(Unit.Instance in, long us, List<String> skus, Runnable next) {
            Unit.Db d = in.unit.db;
            in.conns.acquire(() -> lockAll(d, new ArrayList<>(new TreeSet<>(skus)), 0, () -> d.cores.acquire(
                    () -> engine.after(us, () -> {
                        d.cores.release();
                        for (String sku : new TreeSet<>(skus)) {
                            rowLocks.get(d.name + "/" + sku).release();
                        }
                        in.conns.release();
                        next.run();
                    }))));
        }

        void lockAll(Unit.Db d, List<String> skus, int i, Runnable next) {
            if (i == skus.size()) {
                next.run();
                return;
            }
            Pool lock = rowLocks.computeIfAbsent(d.name + "/" + skus.get(i), k -> new Pool(engine, 1,
                    Integer.MAX_VALUE));
            long asked = engine.now();
            lock.acquire(() -> {
                lockWait.add(engine.now() - asked);
                lockAll(d, skus, i + 1, next);
            });
        }

        /** Enters a process: one worker thread, or a refusal if every thread is busy and the queue is full. */
        void enter(Unit u, Consumer<Unit.Instance> work, Runnable refusedFn) {
            Unit.Instance in = u.pick();
            if (in == null || !in.threads.acquire(() -> work.accept(in))) {
                refused++;
                refusedFn.run();
            }
        }

        /**
         * A synchronous RPC with a per-attempt timeout; a refusal (every thread busy) is
         * retried on another instance when the call is idempotent, a timeout is not.
         *
         * @param caller  the calling instance (pays the serialisation CPU)
         * @param target  the service
         * @param timeout per-attempt deadline
         * @param work    the callee's work: runs on a callee instance with a worker thread held,
         *                and reports null (ok) or the error it answers with
         * @param reply   gets null (ok) or the failure
         */
        void rpc(Unit.Instance caller, Unit target, long timeout, BiConsumer<Unit.Instance, Consumer<Kind>> work,
                 Consumer<Kind> reply) {
            attempt(caller, target, timeout, 1, work, reply);
        }

        void attempt(Unit.Instance caller, Unit target, long timeout, int n,
                     BiConsumer<Unit.Instance, Consumer<Kind>> work, Consumer<Kind> reply) {
            hops++;
            if (caller.unit == ordersU || target == ordersU) {
                checkoutHops++;
            }
            boolean[] answered = {false};
            engine.after(timeout, () -> {
                if (!answered[0]) {
                    answered[0] = true;
                    rpcTimeouts++;
                    reply.accept(Kind.TIMEOUT);
                }
            });
            cpu(caller, c.callerSerCpu(), () -> engine.after(c.networkOneWay(), () -> {
                Unit.Instance in = target.pick();
                boolean taken = in != null && in.threads.acquire(() -> cpu(in, c.calleeSerCpu(), () -> work.accept(in,
                        answer -> {
                            in.threads.release();
                            engine.after(c.networkOneWay(), () -> {
                                if (!answered[0]) {
                                    answered[0] = true;
                                    reply.accept(answer);
                                }
                            });
                        })));
                if (!taken) {
                    refused++;
                    engine.after(c.networkOneWay(), () -> {
                        if (answered[0]) {
                            return;
                        }
                        answered[0] = true;
                        if (n < 3) {
                            retries++;
                            long backoff = (10 * MS << (n - 1)) / 2 + (long) (rnd.nextDouble() * (10 * MS << (n - 1)) / 2);
                            engine.after(backoff, () -> attempt(caller, target, timeout, n + 1, work, reply));
                        } else {
                            reply.accept(Kind.UNAVAILABLE);
                        }
                    });
                }
            }));
        }

        long pspLatency() {
            double mean = sc.slowAt(engine.now()) ? c.pspSlow() : c.pspMean();
            double l = mean * (0.75 + 0.5 * rnd.nextDouble());
            if (rnd.nextDouble() < 0.01) {
                l *= c.pspTailFactor();
            }
            return (long) l;
        }

        // ---------------------------------------------------------------- customers

        Second second(long t) {
            return seconds.computeIfAbsent((int) (t / S), k -> new Second());
        }

        /** Answers a read once (a late answer after the edge timeout is ignored). */
        Consumer<Boolean> readAnswer(long start) {
            boolean[] done = {false};
            Consumer<Boolean> answer = ok -> {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                long lat = engine.now() - start;
                readLat.add(lat);
                boolean bad = !ok || lat > READ_SLO;
                if (!ok) {
                    readFailed++;
                }
                Second s = second(start);
                s.reads++;
                if (bad) {
                    s.readsBad++;
                }
                if (sc.slowAt(start)) {
                    readsInSlow++;
                    if (bad) {
                        readsBadInSlow++;
                    }
                }
            };
            engine.after(READ_EDGE_TIMEOUT, () -> answer.accept(false));
            return answer;
        }

        /** Answers a checkout once; a confirmation after the customer gave up is counted as late. */
        final class CheckoutAnswer {
            final long start = engine.now();
            boolean done;

            CheckoutAnswer() {
                engine.after(CHECKOUT_EDGE_TIMEOUT, () -> answer(CheckoutOutcome.FAILED));
            }

            void answer(CheckoutOutcome o) {
                if (done) {
                    if (o == CheckoutOutcome.CONFIRMED || o == CheckoutOutcome.PENDING) {
                        lateConfirmed++;
                    }
                    return;
                }
                done = true;
                checkoutLat.add(engine.now() - start);
                Second s = second(start);
                if (o == CheckoutOutcome.PAYMENT_DECLINED) {
                    declined++;
                    return;
                }
                s.checkouts++;
                if (o == CheckoutOutcome.CONFIRMED || o == CheckoutOutcome.PENDING) {
                    confirmed++;
                    s.checkoutsOk++;
                } else {
                    failedCheckouts++;
                }
            }
        }

        void arrive() {
            long now = engine.now();
            if (now >= sc.duration()) {
                return;
            }
            requests++;
            double r = rnd.nextDouble();
            String sku = Seed.sku(zipf.next());
            if (r < READS) {
                reads++;
                Consumer<Boolean> answer = readAnswer(now);
                if (micro) {
                    microRead(sku, answer);
                } else {
                    monoRead(sku, answer);
                }
            } else if (r < READS + CARTS) {
                String user = "browse-" + (++users);
                Consumer<Boolean> answer = ok -> {
                    if (!ok) {
                        cartFailed++;
                    }
                };
                if (micro) {
                    microCart(user, sku, answer);
                } else {
                    monoCart(user, sku, answer);
                }
            } else {
                checkouts++;
                String user = (rnd.nextDouble() < DECLINED ? "declined-" : "buyer-") + (++users);
                // The buyer filled the cart earlier (setup, not timed): 1 to 3 lines.
                int lines = 1 + rnd.nextInt(3);
                for (int i = 0; i < lines; i++) {
                    cart.add(user, Seed.sku(zipf.next()), 1 + rnd.nextInt(2));
                }
                CheckoutAnswer answer = new CheckoutAnswer();
                String checkoutId = "c" + users;
                if (micro) {
                    microCheckout(user, checkoutId, answer);
                } else {
                    monoCheckout(user, checkoutId, answer);
                }
            }
            double rate = sc.rpsAt(now);
            long gap = Math.max(1, (long) (-Math.log(1 - rnd.nextDouble()) / rate * S));
            engine.after(gap, this::arrive);
        }

        static List<String> skus(List<CartLine> lines) {
            List<String> out = new ArrayList<>();
            for (CartLine l : lines) {
                out.add(l.sku());
            }
            return out;
        }

        // ---------------------------------------------------------------- monolith flows

        void monoRead(String sku, Consumer<Boolean> answer) {
            enter(mono, in -> cpu(in, c.parseCpu() + c.productCpu(), () -> db(in, c.productDb(), () -> {
                catalog.product(sku);
                in.threads.release();
                answer.accept(true);
            })), () -> answer.accept(false));
        }

        void monoCart(String user, String sku, Consumer<Boolean> answer) {
            enter(mono, in -> cpu(in, c.parseCpu() + c.cartAddCpu(), () -> db(in, c.validateDb(),
                    () -> db(in, c.cartWriteDb(), () -> {
                        cart.add(user, sku, 1);
                        in.threads.release();
                        answer.accept(true);
                    }))), () -> answer.accept(false));
        }

        void monoCheckout(String user, String checkoutId, CheckoutAnswer answer) {
            enter(mono, in -> {
                if (bulkhead && !in.checkoutPermits.tryAcquire()) {
                    refused++;
                    in.threads.release();
                    answer.answer(CheckoutOutcome.FAILED); // fail fast: 503 with Retry-After
                    return;
                }
                Consumer<CheckoutResult> finish = r -> cpu(in, c.checkoutCpu() / 2, () -> {
                    if (!r.compensations().isEmpty()) {
                        compensations++;
                    }
                    if (bulkhead) {
                        in.checkoutPermits.release();
                    }
                    in.threads.release();
                    answer.answer(r.outcome());
                });
                cpu(in, c.parseCpu() + c.checkoutCpu() / 2, () -> db(in, c.cartReadDb(), () -> db(in, c.pricesDb(),
                        () -> {
                            Prepared p = monoOrders.prepare(user, checkoutId);
                            db(in, c.paymentDb(), () -> {
                                long lat = pspLatency();
                                boolean timedOut = lat > c.pspTimeout();
                                // the worker thread waits for the provider: no core, but the thread is held
                                engine.after(Math.min(lat, c.pspTimeout()), () -> {
                                    psp.setTimedOut(timedOut);
                                    PaymentResult paid = null;
                                    RuntimeException error = null;
                                    try {
                                        paid = monoOrders.pay(p);
                                    } catch (DependencyException e) {
                                        error = e;
                                    } finally {
                                        psp.setTimedOut(false);
                                    }
                                    PaymentResult result = paid;
                                    RuntimeException err = error;
                                    db(in, c.paymentDb(), () -> {
                                        if (result == null) {
                                            finish.accept(monoOrders.paymentFailed(p, err));
                                        } else if (result.approved()) {
                                            // the ONE local transaction: stock rows, order, cart
                                            dbLocked(in, c.monolithTxDb(), skus(p.lines()),
                                                    () -> finish.accept(monoOrders.commit(p, result)));
                                        } else {
                                            db(in, c.orderWriteDb(), () -> finish.accept(monoOrders.commit(p,
                                                    result)));
                                        }
                                    });
                                });
                            });
                        })));
            }, () -> answer.answer(CheckoutOutcome.FAILED));
        }

        // ---------------------------------------------------------------- microservices flows

        void microRead(String sku, Consumer<Boolean> answer) {
            enter(gateway, g -> cpu(g, c.gatewayCpu(), () -> rpc(g, catalogU, c.rpcTimeout(),
                    (in, done) -> cpu(in, c.productCpu(), () -> db(in, c.productDb(), () -> {
                        catalog.product(sku);
                        done.accept(null);
                    })), k -> {
                        g.threads.release();
                        answer.accept(k == null);
                    })), () -> answer.accept(false));
        }

        void microCart(String user, String sku, Consumer<Boolean> answer) {
            enter(gateway, g -> cpu(g, c.gatewayCpu(), () -> rpc(g, cartU, c.rpcTimeout(),
                    (in, done) -> cpu(in, c.cartAddCpu(), () -> rpc(in, catalogU, c.rpcTimeout(),
                            (cat, d2) -> cpu(cat, c.calleeSerCpu(), () -> db(cat, c.validateDb(), () -> d2.accept(null))),
                            k -> {
                                if (k != null) {
                                    done.accept(Kind.UNAVAILABLE);
                                    return;
                                }
                                db(in, c.cartWriteDb(), () -> {
                                    cart.add(user, sku, 1);
                                    done.accept(null);
                                });
                            })), k -> {
                        g.threads.release();
                        answer.accept(k == null);
                    })), () -> answer.accept(false));
        }

        void microCheckout(String user, String checkoutId, CheckoutAnswer answer) {
            CheckoutResult[] holder = new CheckoutResult[1];
            boolean[] late = {false};
            enter(gateway, g -> cpu(g, c.gatewayCpu(), () -> rpc(g, ordersU, c.checkoutRpcTimeout(),
                    (o, done) -> sagaStart(o, user, checkoutId, r -> {
                        holder[0] = r;
                        if (!r.compensations().isEmpty()) {
                            compensations++;
                        }
                        if (answer.done && r.ok()) {
                            late[0] = true;
                            lateConfirmed++;
                        }
                        done.accept(null);
                    }), k -> {
                        g.threads.release();
                        if (!answer.done) {
                            answer.answer(k == null && holder[0] != null ? holder[0].outcome() : CheckoutOutcome.FAILED);
                        } else if (holder[0] != null && holder[0].ok() && !late[0]) {
                            lateConfirmed++;
                        }
                    })), () -> answer.answer(CheckoutOutcome.FAILED));
        }

        /** A short internal call: some CPU and one statement on the callee. */
        BiConsumer<Unit.Instance, Consumer<Kind>> small(long dbMicros) {
            return (in, done) -> cpu(in, 200, () -> db(in, dbMicros, () -> done.accept(null)));
        }

        void sagaStart(Unit.Instance o, String user, String checkoutId, Consumer<CheckoutResult> end) {
            cpu(o, c.checkoutCpu() / 4, () -> rpc(o, cartU, c.rpcTimeout(), small(c.cartReadDb()), kCart -> {
                Consumer<Kind> afterPrices = kCat -> db(o, c.orderWriteDb(), () -> {
                    links.set("cart", kCart);
                    links.set("catalog", kCat);
                    SagaRun run;
                    try {
                        run = saga.start(user, checkoutId);
                    } finally {
                        links.healAll();
                    }
                    if (run.failed()) {
                        sagaCompensate(o, run, end);
                    } else {
                        sagaReserve(o, run, end);
                    }
                });
                if (kCart != null) {
                    afterPrices.accept(null);
                } else {
                    rpc(o, catalogU, c.rpcTimeout(), small(c.pricesDb()), afterPrices);
                }
            }));
        }

        void sagaReserve(Unit.Instance o, SagaRun run, Consumer<CheckoutResult> end) {
            db(o, c.orderWriteDb(), () -> rpc(o, inventoryU, c.rpcTimeout(),
                    (in, done) -> cpu(in, 300, () -> dbLocked(in, c.reserveDb(), skus(run.lines()),
                            () -> done.accept(null))), k -> {
                        links.set("inventory", k);
                        SagaRun next;
                        try {
                            next = saga.reserve(run);
                        } finally {
                            links.healAll();
                        }
                        cpu(o, c.checkoutCpu() / 4, () -> {
                            if (next.failed()) {
                                sagaCompensate(o, next, end);
                            } else {
                                db(o, c.orderWriteDb(), () -> sagaCharge(o, next, end)); // log RESERVED
                            }
                        });
                    }));
        }

        void sagaCharge(Unit.Instance o, SagaRun run, Consumer<CheckoutResult> end) {
            boolean[] pspTimedOut = {false};
            db(o, c.orderWriteDb(), () -> rpc(o, paymentsU, c.paymentRpcTimeout(),
                    (in, done) -> cpu(in, 300, () -> db(in, c.paymentDb(), () -> {
                        long lat = pspLatency();
                        boolean timedOut = lat > c.pspTimeout();
                        engine.after(Math.min(lat, c.pspTimeout()), () -> db(in, c.paymentDb(), () -> {
                            pspTimedOut[0] = timedOut;
                            done.accept(timedOut ? Kind.TIMEOUT : null);
                        }));
                    })), k -> {
                        if (k != null && pspTimedOut[0]) {
                            psp.setTimedOut(true); // the payments service ran and the provider timed out
                        } else {
                            links.set("payments", k); // the call never got an answer (or was refused)
                        }
                        SagaRun next;
                        try {
                            next = saga.charge(run);
                        } finally {
                            psp.setTimedOut(false);
                            links.healAll();
                        }
                        cpu(o, c.checkoutCpu() / 4, () -> {
                            if (next.failed()) {
                                sagaCompensate(o, next, end);
                            } else {
                                db(o, c.orderWriteDb(), () -> sagaComplete(o, next, end)); // log CHARGED
                            }
                        });
                    }));
        }

        /**
         * The last three pieces of work. The saga clears the cart before it writes the confirmation;
         * here the write comes first, which costs exactly the same.
         */
        void sagaComplete(Unit.Instance o, SagaRun run, Consumer<CheckoutResult> end) {
            db(o, c.orderWriteDb(), () -> rpc(o, inventoryU, c.rpcTimeout(),
                    (in, done) -> cpu(in, 200, () -> dbLocked(in, c.stockCommitDb(), skus(run.lines()),
                            () -> done.accept(null))), kInv -> db(o, c.orderWriteDb(),
                            () -> rpc(o, cartU, c.rpcTimeout(), small(c.cartWriteDb()), kCart -> {
                                links.set("inventory", kInv);
                                links.set("cart", kCart);
                                CheckoutResult r;
                                try {
                                    r = saga.complete(run);
                                } finally {
                                    links.healAll();
                                }
                                cpu(o, c.checkoutCpu() / 4, () -> end.accept(r));
                            }))));
        }

        void sagaCompensate(Unit.Instance o, SagaRun run, Consumer<CheckoutResult> end) {
            if (run.lines().isEmpty()) {
                end.accept(saga.compensate(run));
                return;
            }
            boolean charged = run.step().ordinal() >= SagaStep.CHARGING.ordinal();
            boolean reserved = run.step().ordinal() >= SagaStep.RESERVING.ordinal();
            Kind[] kinds = new Kind[2];
            Runnable finish = () -> db(o, c.orderWriteDb(), () -> {
                links.set("payments", kinds[0]);
                links.set("inventory", kinds[1]);
                CheckoutResult r;
                try {
                    r = saga.compensate(run);
                } finally {
                    links.healAll();
                }
                end.accept(r);
            });
            Runnable release = () -> {
                if (!reserved) {
                    finish.run();
                    return;
                }
                rpc(o, inventoryU, c.rpcTimeout(), (in, done) -> cpu(in, 200, () -> dbLocked(in, c.reserveDb(),
                        skus(run.lines()), () -> done.accept(null))), k -> {
                            kinds[1] = k;
                            finish.run();
                        });
            };
            if (charged) {
                rpc(o, paymentsU, c.rpcTimeout(), small(c.paymentDb()), k -> {
                    kinds[0] = k;
                    release.run();
                });
            } else {
                release.run();
            }
        }

        // ---------------------------------------------------------------- autoscaler and accounting

        void autoscale() {
            for (Unit u : units) {
                long busy = 0;
                int readyCores = 0;
                for (Unit.Instance in : u.instances) {
                    long area = in.cores.busyArea();
                    if (in.ready(engine.now())) {
                        busy += area - in.lastBusyArea;
                        readyCores += u.coresEach;
                    }
                    in.lastBusyArea = area;
                }
                double util = readyCores == 0 ? 0 : busy / (double) (readyCores * AUTOSCALE_EVERY);
                u.lastUtilization = util;
                int n = u.instances.size();
                int desired = Math.min(u.max, (int) Math.ceil(u.ready() * util / AUTOSCALE_TARGET));
                for (int i = n; i < desired; i++) {
                    u.launch(engine.now() + PROVISION_DELAY);
                }
            }
            if (engine.now() + AUTOSCALE_EVERY <= sc.duration() + DRAIN) {
                engine.after(AUTOSCALE_EVERY, this::autoscale);
            }
        }

        void tick() {
            int appCores = 0;
            int processes = dbs.size();
            double mem = 0;
            for (Unit u : units) {
                appCores += u.cores();
                processes += u.instances.size();
                mem += u.instances.size() * u.memoryGbEach;
            }
            int dbCores = dbCores();
            if (engine.now() < sc.duration()) {
                coreSeconds += (appCores + dbCores) * 0.1;
                second(engine.now()).appCores = Math.max(second(engine.now()).appCores, appCores);
            }
            peakAppCores = Math.max(peakAppCores, appCores);
            peakProcesses = Math.max(peakProcesses, processes);
            peakMemory = Math.max(peakMemory, mem);
            if (engine.now() + S / 10 <= sc.duration() + DRAIN) {
                engine.after(S / 10, this::tick);
            }
        }

        String instances() {
            StringBuilder b = new StringBuilder();
            for (Unit u : units) {
                if (b.length() > 0) {
                    b.append(", ");
                }
                b.append(u.name).append(' ').append(u.instances.size());
            }
            return b.toString();
        }

        int dbCores() {
            int n = 0;
            for (Unit.Db d : dbs) {
                n += d.coreCount;
            }
            return n;
        }

        // ---------------------------------------------------------------- run and check

        SimResult execute() {
            engine.at(0, this::arrive);
            engine.at(0, this::tick);
            engine.at(AUTOSCALE_EVERY, this::autoscale);
            engine.runUntil(sc.duration() + DRAIN);
            long recovered = 0;
            if (micro) {
                recovered = saga.recover(); // the background job, after the drain
            }
            double busy = 0;
            for (Unit u : units) {
                for (Unit.Instance in : u.instances) {
                    busy += in.cores.busyArea() / (double) S;
                }
            }
            int peakConns = 0;
            for (Unit.Db d : dbs) {
                peakConns = Math.max(peakConns, d.peakAllocated);
            }
            long nonDeclined = checkouts - declined;
            List<SimResult.Point> timeline = new ArrayList<>();
            for (int s = 0; s < sc.duration() / S; s++) {
                Second x = seconds.getOrDefault(s, new Second());
                timeline.add(new SimResult.Point(s, x.appCores,
                        x.reads == 0 ? 0 : round1(100.0 * x.readsBad / x.reads),
                        x.checkouts == 0 ? 100 : round1(100.0 * x.checkoutsOk / x.checkouts)));
            }
            return new SimResult(cfg.architecture().label(), sc.name(), requests, checkouts, confirmed, declined,
                    failedCheckouts, nonDeclined == 0 ? 0 : round1(100.0 * confirmed / nonDeclined),
                    checkoutLat.quantileMs(0.50), checkoutLat.quantileMs(0.95), checkoutLat.quantileMs(0.99),
                    reads, readFailed, readLat.quantileMs(0.50), readLat.quantileMs(0.99), readsInSlow,
                    readsInSlow == 0 ? 0 : round1(100.0 * readsBadInSlow / readsInSlow), cartFailed,
                    checkouts == 0 ? 0 : Math.round(100.0 * checkoutHops / checkouts) / 100.0, compensations,
                    retries, rpcTimeouts, refused, peakAppCores, dbCores(), round1(coreSeconds), round1(busy),
                    peakProcesses, instances(), round1(peakMemory), peakConns, lockWait.quantileMs(0.99), lateConfirmed,
                    recovered, consistent(), timeline);
        }

        long checkoutHops;

        /** Every confirmed order has a kept payment and sold stock; nothing else holds stock or money. */
        boolean consistent() {
            List<Order> orders = micro ? saga.orders() : monoOrders.orders();
            Map<String, Integer> sold = new HashMap<>();
            for (Order o : orders) {
                Payment p = payments.payment(o.id()).orElse(null);
                boolean kept = p != null && p.status() == PaymentStatus.APPROVED;
                ReservationState rs = inventory.reservation(o.id()).orElse(null);
                if (o.status() == OrderStatus.CONFIRMED) {
                    if (!kept || rs != ReservationState.COMMITTED) {
                        return false;
                    }
                    for (CartLine l : o.lines()) {
                        sold.merge(l.sku(), l.qty(), Integer::sum);
                    }
                } else {
                    if (kept || rs == ReservationState.RESERVED || rs == ReservationState.COMMITTED) {
                        return false;
                    }
                }
            }
            for (int i = 1; i <= SKUS; i++) {
                String sku = Seed.sku(i);
                if (inventory.available(sku) != STOCK - sold.getOrDefault(sku, 0)) {
                    return false;
                }
            }
            return true;
        }
    }
}
