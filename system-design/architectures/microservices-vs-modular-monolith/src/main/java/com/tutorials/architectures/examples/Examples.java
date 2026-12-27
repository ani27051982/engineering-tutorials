package com.tutorials.architectures.examples;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.boundaries.ModuleDependencyChecker;
import com.tutorials.architectures.db.ConflictException;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.db.Tx;
import com.tutorials.architectures.http.Json;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.Prepared;
import com.tutorials.architectures.modules.orders.ProcessCrash;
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
import com.tutorials.architectures.monolith.MonolithApp;
import com.tutorials.architectures.monolith.StranglerPayments;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.shared.DependencyException.Kind;
import com.tutorials.architectures.sim.Capacity;
import com.tutorials.architectures.sim.CostModel;
import com.tutorials.architectures.sim.Links;
import com.tutorials.architectures.sim.Simulation.Architecture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The six worked examples. Each returns plain maps and lists, so the same output is printed
 * by {@code make examples} / {@code make run-all} and compared with
 * {@code tests/regression/golden/<name>.json} by the regression tests. Everything runs
 * in-process with fixed data (no HTTP, no wall clock): same output on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private static final String BUYER = "alice";

    private Examples() {
    }

    /** @return example name to its scenario, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("one_checkout", Examples::oneCheckout);
        m.put("failure_modes", Examples::failureModes);
        m.put("consistency", Examples::consistency);
        m.put("deployment_and_ownership", Examples::deploymentAndOwnership);
        m.put("scaling", Examples::scaling);
        m.put("migration", Examples::migration);
        return m;
    }

    /**
     * Prints every example as JSON.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            System.out.println("== " + e.getKey());
            System.out.println(Json.write(e.getValue().get()));
        }
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static Map<String, Object> result(CheckoutResult r) {
        return map("order", r.orderId(), "outcome", r.outcome().name(), "amount_cents", r.amountCents(),
                "steps", r.steps(), "compensations", r.compensations());
    }

    static double round2(double x) {
        return Math.round(x * 100.0) / 100.0;
    }

    /** Fills a cart: two of sku-001 and one of sku-002. */
    static void fill(CartApi cart, String user) {
        cart.add(user, "sku-001", 2);
        cart.add(user, "sku-002", 1);
    }

    // ------------------------------------------------------------------ 1

    /**
     * Example 1: one checkout of the same cart through both deployments: the steps each
     * takes, the module calls and network hops, the database transactions, and where the
     * unloaded latency goes.
     *
     * @return both checkouts side by side
     */
    public static Object oneCheckout() {
        Worlds.Monolith mono = Worlds.monolith(5, 100);
        fill(mono.cart, BUYER);
        long before = mono.db.commits();
        Map<String, Long> callsBefore = mono.moduleCalls();
        CheckoutResult m = mono.orders.checkout(BUYER, "first");
        Map<String, Long> monoCalls = new LinkedHashMap<>();
        mono.moduleCalls().forEach((k, v) -> monoCalls.put(k, v - callsBefore.get(k)));

        Worlds.Micro micro = Worlds.micro(5, 100);
        fill(micro.cartService, BUYER);
        Map<String, Long> commitsBefore = micro.commits();
        Map<String, Long> netBefore = micro.calls();
        CheckoutResult s = micro.orders().checkout(BUYER, "first");
        Map<String, Long> commits = new LinkedHashMap<>();
        micro.commits().forEach((k, v) -> commits.put(k, v - commitsBefore.get(k)));
        Map<String, Long> net = new LinkedHashMap<>();
        long hops = 1; // gateway to orders
        for (Map.Entry<String, Long> e : micro.calls().entrySet()) {
            net.put(e.getKey(), e.getValue() - netBefore.get(e.getKey()));
            hops += net.get(e.getKey());
        }

        CostModel c = CostModel.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cart", List.of("2 x sku-001 (5.00)", "1 x sku-002 (6.00)"));
        out.put("monolith", map("result", result(m), "module_calls_in_process", monoCalls, "network_hops", 0L,
                "databases", 1, "transactions_committed", mono.db.commits() - before,
                "unloaded_latency_ms", breakdown(Architecture.MONOLITH, c)));
        out.put("microservices", map("result", result(s), "network_calls_from_orders", net, "network_hops", hops,
                "databases", micro.dbs.size(), "transactions_committed", commits,
                "unloaded_latency_ms", breakdown(Architecture.MICROSERVICES, c)));
        out.put("same_outcome", m.outcome() == s.outcome() && m.amountCents() == s.amountCents());
        return out;
    }

    /** The serial steps of one checkout with no load, from the cost model the simulation uses. */
    static Map<String, Object> breakdown(Architecture a, CostModel c) {
        double cpu = 0;
        double db = 0;
        for (Map.Entry<String, Double> e : Capacity.demand(a, "checkout", c).entrySet()) {
            if (e.getKey().startsWith("cpu:")) {
                cpu += e.getValue();
            } else {
                db += e.getValue();
            }
        }
        int hops = a == Architecture.MICROSERVICES ? Capacity.hopsPerCheckout() : 0;
        double network = hops * 2 * c.networkOneWay() / 1000.0;
        double psp = c.pspMean() / 1000.0;
        return map("cpu_and_serialisation", round2(cpu), "database", round2(db), "network", round2(network),
                "payment_provider", round2(psp), "total", round2(cpu + db + network + psp),
                "total_without_provider", round2(cpu + db + network));
    }

    // ------------------------------------------------------------------ 2

    static String attempt(Supplier<Object> call) {
        try {
            Object r = call.get();
            return r instanceof CheckoutResult cr ? cr.outcome().name()
                    + (cr.compensations().isEmpty() ? "" : " (compensated: " + String.join("; ", cr.compensations())
                    + ")") : "ok";
        } catch (DependencyException e) {
            return "503 " + e.getMessage();
        } catch (RuntimeException e) {
            return "error " + e.getMessage();
        }
    }

    /** One customer journey on a microservices deployment with one link failing. */
    static Map<String, Object> microWith(String failing, Kind kind) {
        Worlds.Micro w = Worlds.micro(5, 100);
        fill(w.cartService, BUYER);
        w.links.fail(failing, kind);
        Map<String, Object> routes = new LinkedHashMap<>();
        routes.put("GET /products", attempt(() -> w.catalog.products(5)));
        routes.put("POST /cart/{user}/items", attempt(() -> w.cartService.add("bob", "sku-003", 1)));
        routes.put("POST /checkout", attempt(() -> w.orders().checkout(BUYER, "c1")));
        w.links.healAll();
        routes.put("stock of sku-001 afterwards", w.inventoryService.available("sku-001"));
        routes.put("money kept by the provider (cents)", (long) w.psp.moneyKept());
        return routes;
    }

    /**
     * Example 2: what fails when one thing fails. The monolith process down takes every
     * route; one service down in the microservices takes only the routes that depend on it
     * (and the catalog is on almost every path). A lost reply after a charge is undone by the
     * saga's compensation, so the customer is not charged for a failed order.
     *
     * @return the failure scenarios
     */
    public static Object failureModes() {
        Map<String, Object> out = new LinkedHashMap<>();

        MonolithApp app = new MonolithApp(5, 100);
        app.addToCart(BUYER, "sku-001", 2);
        app.stop("process");
        Map<String, Object> down = new LinkedHashMap<>();
        down.put("GET /products", attempt(() -> app.products(5)));
        down.put("POST /cart/{user}/items", attempt(() -> app.addToCart("bob", "sku-003", 1)));
        down.put("POST /checkout", attempt(() -> app.checkout(BUYER, "c1")));
        app.close();
        out.put("monolith: the process is down (all replicas, or a bad deploy)", down);

        Worlds.Monolith mono = Worlds.monolith(5, 100);
        fill(mono.cart, BUYER);
        mono.psp.setDown(true);
        Map<String, Object> pspDown = new LinkedHashMap<>();
        pspDown.put("GET /products", attempt(() -> mono.catalog.products(5)));
        pspDown.put("POST /cart/{user}/items", attempt(() -> mono.cart.add("bob", "sku-003", 1)));
        pspDown.put("POST /checkout", attempt(() -> mono.orders.checkout(BUYER, "c1")));
        pspDown.put("stock of sku-001 afterwards", mono.inventory.available("sku-001"));
        out.put("monolith: the payment provider is down", pspDown);

        out.put("microservices: payments service down", microWith("payments", Kind.UNAVAILABLE));
        out.put("microservices: inventory service down", microWith("inventory", Kind.UNAVAILABLE));
        out.put("microservices: catalog service down", microWith("catalog", Kind.UNAVAILABLE));

        // A reply lost on the way back: the payments service charged, orders saw a timeout.
        Worlds.Micro w = Worlds.micro(5, 100);
        fill(w.cartService, BUYER);
        PaymentsApi lossy = new PaymentsApi() {
            private boolean dropped;

            @Override
            public PaymentResult charge(String id, String userId, long amount) {
                PaymentResult r = w.payments.charge(id, userId, amount);
                if (!dropped) {
                    dropped = true;
                    throw new DependencyException("payments", Kind.TIMEOUT, "no reply within 2500 ms");
                }
                return r;
            }

            @Override
            public PaymentStatus refundIfCharged(String id) {
                return w.payments.refundIfCharged(id);
            }

            @Override
            public Optional<Payment> payment(String id) {
                return w.payments.payment(id);
            }

            @Override
            public List<Payment> unsettled() {
                return w.payments.unsettled();
            }
        };
        SagaOrders orders = Orders.saga(new Database("orders-db-2").claimSchema(Orders.MODULE, Orders.MODULE),
                w.catalog, w.cart, w.inventory, lossy, SagaOptions.defaults(), w.clock);
        CheckoutResult r = orders.checkout(BUYER, "lost-reply");
        out.put("microservices: the payment reply is lost after the charge", map(
                "checkout", result(r),
                "provider charges", (long) w.psp.approvedCharges(),
                "provider refunds", (long) w.psp.refunded(),
                "money kept by the provider (cents)", (long) w.psp.moneyKept(),
                "stock of sku-001 afterwards", w.inventoryService.available("sku-001")));
        return out;
    }

    // ------------------------------------------------------------------ 3

    /**
     * Example 3: consistency. (a) The saga's intermediate state is visible: a declined buyer
     * holds the last unit long enough to turn another buyer away; the monolith's single
     * transaction never shows it. (b) Without read validation two transactions sell the same
     * last unit (lost update). (c) A crash in the middle of a saga: with the durable saga log
     * recovery releases the stock, without it the stock stays held forever. (d) Keeping the
     * monolith's "one transaction" over remote services is not atomic.
     *
     * @return the four demonstrations
     */
    public static Object consistency() {
        Map<String, Object> out = new LinkedHashMap<>();

        // (a) intermediate state
        Worlds.Micro w = Worlds.micro(3, 1);
        w.cartService.add("declined-dave", "sku-001", 1);
        w.cartService.add("erin", "sku-001", 1);
        SagaOrders saga = w.orders();
        SagaRun dave = saga.reserve(saga.start("declined-dave", "dave"));
        CheckoutResult erin = saga.checkout("erin", "erin");
        int whileHeld = w.inventoryService.available("sku-001");
        CheckoutResult daveDone = saga.compensate(saga.charge(dave));
        int after = w.inventoryService.available("sku-001");

        Worlds.Monolith m = Worlds.monolith(3, 1);
        m.cart.add("declined-dave", "sku-001", 1);
        m.cart.add("erin", "sku-001", 1);
        Prepared p = m.orders.prepare("declined-dave", "dave");
        PaymentResult paid = m.orders.pay(p);
        CheckoutResult erinMono = m.orders.checkout("erin", "erin");
        CheckoutResult daveMono = m.orders.commit(p, paid);
        out.put("a_intermediate_state", map(
                "setup", "1 unit of sku-001 left; dave's card will be declined; erin checks out while dave's "
                        + "checkout is in flight",
                "microservices", map("dave reserved the last unit", dave.step().name(),
                        "erin", erin.outcome().name(), "available while dave held it", whileHeld,
                        "dave", daveDone.outcome().name(), "dave compensations", daveDone.compensations(),
                        "available after dave's compensation", after,
                        "result", "erin was turned away for stock nobody bought"),
                "monolith", map("dave", daveMono.outcome().name(), "erin", erinMono.outcome().name(),
                        "available", m.inventory.available("sku-001"),
                        "result", "the stock is only touched inside the commit, after the payment")));

        // (b) lost update
        out.put("b_lost_update", map(
                "setup", "1 unit of sku-001; two checkouts reserve it in overlapping transactions",
                "database without read validation", lostUpdate(false),
                "database with optimistic concurrency control", lostUpdate(true)));

        // (c) crash mid-saga
        out.put("c_crash_after_reserving", map(
                "with the durable saga log", crash(true),
                "without the saga log (state only in memory)", crash(false)));

        // (d) one transaction over remote services
        out.put("d_local_transaction_over_remote_services", remoteTransaction());
        return out;
    }

    static Map<String, Object> lostUpdate(boolean validate) {
        Database db = new Database("shop-db", validate);
        InventoryApi inv = Inventory.create(db.claimSchema(Inventory.MODULE, Inventory.MODULE));
        inv.setStock("sku-001", 1);
        Tx t1 = db.begin();
        Tx t2 = db.begin();
        ReserveResult r1 = db.bind(t1, () -> inv.reserve("ord-1", Map.of("sku-001", 1)));
        ReserveResult r2 = db.bind(t2, () -> inv.reserve("ord-2", Map.of("sku-001", 1)));
        List<String> commits = new ArrayList<>();
        for (Tx t : List.of(t1, t2)) {
            try {
                db.commit(t);
                commits.add("committed");
            } catch (ConflictException e) {
                commits.add("conflict, rolled back (the checkout retries and sees no stock)");
            }
        }
        long held = Stream.of("ord-1", "ord-2").filter(id -> inv.reservation(id).isPresent()).count();
        return map("reserve calls", List.of(r1.name(), r2.name()), "commits", commits,
                "reservations stored", held, "stock row available", inv.available("sku-001"),
                "oversold", held > 1);
    }

    static Map<String, Object> crash(boolean durable) {
        Worlds.Micro w = Worlds.micro(3, 10, new SagaOptions(durable, SagaStep.RESERVED));
        fill(w.cartService, BUYER);
        String crashed;
        try {
            w.orders().checkout(BUYER, "crash");
            crashed = "no crash";
        } catch (ProcessCrash e) {
            crashed = e.getMessage();
        }
        int held = w.inventoryService.available("sku-001");
        w.clock.advance(10_000_000);
        SagaOrders restarted = w.restartOrders(new SagaOptions(durable, null));
        int recovered = restarted.recover();
        return map("crash", crashed, "sku-001 available after the crash", held,
                "sagas recovered after the restart", recovered,
                "sku-001 available after recovery", w.inventoryService.available("sku-001"),
                "order", restarted.order("ord-crash").map(o -> o.status().name()).orElse("none"));
    }

    static Map<String, Object> remoteTransaction() {
        Links net = new Links();
        CatalogApi catalog = Catalog.create(new Database("catalog-db").claimSchema(Catalog.MODULE, Catalog.MODULE));
        InventoryApi inventory = Inventory.create(new Database("inventory-db").claimSchema(Inventory.MODULE,
                Inventory.MODULE));
        Seed.apply(catalog, inventory, 3, 10);
        CartApi cart = Carts.create(new Database("cart-db").claimSchema(Carts.MODULE, Carts.MODULE), catalog);
        FakePaymentProvider psp = new FakePaymentProvider();
        PaymentsApi payments = Payments.create(new Database("payments-db").claimSchema(Payments.MODULE,
                Payments.MODULE), psp);
        TransactionalOrders orders = Orders.transactional(new Database("orders-db").claimSchema(Orders.MODULE,
                Orders.MODULE), net.wrap("catalog", CatalogApi.class, catalog), net.wrap("cart", CartApi.class, cart),
                net.wrap("inventory", InventoryApi.class, inventory), net.wrap("payments", PaymentsApi.class,
                        payments));
        fill(cart, BUYER);
        Prepared p = orders.prepare(BUYER, "remote");
        PaymentResult paid = orders.pay(p);
        net.fail("cart", Kind.UNAVAILABLE); // the last statement of the "transaction" fails
        CheckoutResult r = orders.commit(p, paid);
        net.healAll();
        return map("setup", "the monolith's checkout code, unchanged, with each module in its own service and "
                        + "database; the cart service fails on the last step (clear the cart)",
                "checkout", result(r),
                "order", orders.order(p.orderId()).map(o -> o.status().name()).orElse("none"),
                "sku-001 available (was 10, cart had 2)", inventory.available("sku-001"),
                "result", "the orders database rolled back, but the inventory service had already committed: "
                        + "2 units sold for an order that was cancelled and refunded");
    }

    // ------------------------------------------------------------------ 4

    /**
     * Example 4: what a change redeploys, who owns what, what each deployment costs to run,
     * and the module boundary check that keeps the monolith modular.
     *
     * @return the tables
     */
    public static Object deploymentAndOwnership() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Set<String>> consumers = new TreeMap<>();
        ModuleDependencyChecker.ALLOWED.forEach((module, deps) -> {
            consumers.computeIfAbsent(module, k -> new TreeSet<>());
            for (String d : deps) {
                consumers.computeIfAbsent(d, k -> new TreeSet<>()).add(module);
            }
        });
        List<Object> changes = new ArrayList<>();
        for (String module : List.of("payments", "catalog", "orders")) {
            changes.add(map("change", "fix inside " + module + " (API unchanged)",
                    "monolith redeploys", "the whole monolith: 5 modules, every replica (rolling)",
                    "microservices redeploys", module + " service only",
                    "tests to run", "monolith: the full suite; microservices: the " + module + " suite plus "
                            + (consumers.get(module).isEmpty() ? "nothing else" : "contract tests of "
                            + consumers.get(module))));
        }
        changes.add(map("change", "payments API changes (new field)",
                "monolith redeploys", "the whole monolith, once: caller and callee change in one commit",
                "microservices redeploys", "payments first (accepts old and new), then orders; old field removed "
                        + "in a third release",
                "tests to run", "monolith: the compiler finds every caller; microservices: contract tests of "
                        + consumers.get("payments")));
        out.put("what_a_change_redeploys", changes);

        Map<String, String> teams = new LinkedHashMap<>();
        teams.put("catalog", "storefront team");
        teams.put("cart", "checkout team");
        teams.put("orders", "checkout team");
        teams.put("inventory", "fulfilment team");
        teams.put("payments", "payments team");
        out.put("ownership", map("module or service to team", teams,
                "monolith", "4 teams share 1 deployable, 1 pipeline, 1 release train and 1 database; each team "
                        + "owns its module's package and schema",
                "microservices", "4 teams own 5 deployables, 5 pipelines and 5 databases; the checkout team owns "
                        + "2 services"));

        List<Object> cost = new ArrayList<>();
        for (Architecture a : List.of(Architecture.MONOLITH, Architecture.MICROSERVICES)) {
            int processes = 0;
            int cores = 0;
            int conns = 0;
            double memory = 0;
            Set<String> dbs = new TreeSet<>();
            int deployables = 0;
            for (Capacity.UnitSpec u : Capacity.specs(a)) {
                deployables++;
                processes += u.min();
                cores += u.min() * u.cores();
                conns += u.min() * u.conns();
                memory += u.min() * u.memoryGb();
                if (u.db() != null) {
                    dbs.add(u.db());
                }
            }
            cost.add(map("architecture", a.label(), "deployables", deployables, "databases", dbs.size(),
                    "app processes at minimum size", processes, "app cores", cores, "memory_gb", memory,
                    "database connections", conns, "pipelines", deployables,
                    "dashboards (one per deployable and per database)", deployables + dbs.size(),
                    "network calls per checkout", a == Architecture.MICROSERVICES ? Capacity.hopsPerCheckout() : 0));
        }
        out.put("operational_cost_at_baseline", cost);

        ModuleDependencyChecker.Report real = ModuleDependencyChecker.check(Path.of("src", "main", "java"));
        long moduleFiles;
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java", "com", "tutorials", "architectures",
                "modules"))) {
            moduleFiles = files.filter(f -> f.toString().endsWith(".java")).count();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Map<String, String> bad = new TreeMap<>();
        bad.put("modules/cart/internal/Sneaky.java", "package com.tutorials.architectures.modules.cart.internal;\n"
                + "import com.tutorials.architectures.modules.inventory.internal.InventoryModule;\n"
                + "import com.tutorials.architectures.modules.orders.Order;\n"
                + "import com.tutorials.architectures.db.Database;\n"
                + "class Sneaky {}\n");
        List<String> found = new ArrayList<>();
        for (ModuleDependencyChecker.Violation v : ModuleDependencyChecker.checkSources(bad).violations()) {
            found.add(v.toString());
        }
        out.put("module_boundary_check", map(
                "module files checked", moduleFiles,
                "violations in this lesson's code", real.violations().size(),
                "module dependencies found", edges(real.edges()),
                "cycles", ModuleDependencyChecker.cycles(real.edges()).size(),
                "a file that breaks the rules is caught", found));
        return out;
    }

    static Map<String, Object> edges(Map<String, Set<String>> g) {
        Map<String, Object> m = new TreeMap<>();
        g.forEach((k, v) -> m.put(k, new ArrayList<>(v)));
        return m;
    }

    // ------------------------------------------------------------------ 5

    /**
     * Example 5: scaling each architecture. Per-request CPU and database cost, then the
     * capacity plan at today's peak, 10x and 100x: the monolith replicates every module and
     * shares one database; the microservices scale the hot services and split the database
     * load, at the price of more CPU per request. The hottest stock row saturates first in both.
     *
     * @return the demand table and the plans
     */
    public static Object scaling() {
        CostModel c = CostModel.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> demand = new LinkedHashMap<>();
        for (Architecture a : List.of(Architecture.MONOLITH, Architecture.MICROSERVICES)) {
            Map<String, Object> byKind = new LinkedHashMap<>();
            for (String kind : List.of("read", "cart", "checkout")) {
                double cpu = 0;
                double db = 0;
                for (Map.Entry<String, Double> e : Capacity.demand(a, kind, c).entrySet()) {
                    if (e.getKey().startsWith("cpu:")) {
                        cpu += e.getValue();
                    } else {
                        db += e.getValue();
                    }
                }
                byKind.put(kind, map("cpu_ms", round2(cpu), "db_ms", round2(db)));
            }
            demand.put(a.label(), byKind);
        }
        out.put("cost_per_request", demand);
        out.put("hottest_sku_share_of_checkouts", round2(Capacity.hottestSkuShare()));
        List<Object> plans = new ArrayList<>();
        for (long rps : List.of(6_000L, 60_000L, 600_000L)) {
            for (Architecture a : List.of(Architecture.MONOLITH, Architecture.MICROSERVICES)) {
                plans.add(Capacity.plan(a, rps, c));
            }
        }
        out.put("plans", plans);
        return out;
    }

    // ------------------------------------------------------------------ 6

    /**
     * Example 6: the strangler fig migration of payments out of the monolith: a router sends
     * a growing share of new payments to the extracted service; old payments stay where they
     * are and can still be refunded; every phase keeps every order correct.
     *
     * @return the phases
     */
    public static Object migration() {
        FakePaymentProvider extractedPsp = new FakePaymentProvider();
        Database paymentsDb = new Database("payments-db");
        PaymentsApi extracted = Payments.create(paymentsDb.claimSchema(Payments.MODULE, Payments.MODULE),
                extractedPsp);
        StranglerPayments router = new StranglerPayments(extracted);
        MonolithApp app = new MonolithApp(5, 1_000, router::wrap);
        List<Object> phases = new ArrayList<>();
        int n = 0;
        List<String> first = new ArrayList<>();
        for (int percent : List.of(0, 10, 50, 100)) {
            router.setPercent(percent);
            long legacyBefore = router.toLegacy();
            long extractedBefore = router.toExtracted();
            int confirmed = 0;
            for (int i = 0; i < 40; i++) {
                String user = "u" + (++n);
                app.addToCart(user, Seed.sku(1 + n % 5), 1);
                if (app.checkout(user, "m" + n).outcome().name().equals("CONFIRMED")) {
                    confirmed++;
                }
                if (n <= 3) {
                    first.add("ord-m" + n);
                }
            }
            phases.add(map("phase", "route " + percent + "% of new payments to the payments service",
                    "checkouts", 40, "confirmed", confirmed,
                    "charged in the monolith", router.toLegacy() - legacyBefore,
                    "charged in the payments service", router.toExtracted() - extractedBefore));
        }
        // An old payment, taken by the monolith in phase 0, is refunded after the switch.
        String old = first.get(0);
        PaymentStatus refunded = router.refundIfCharged(old);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("phases", phases);
        out.put("refund of an old payment after 100%", map("payment", old, "status", refunded.name(),
                "served by", "the monolith's payments module (the row lives there)"));
        out.put("payments service database", map("schemas", paymentsDb.schemas(),
                "write transactions", paymentsDb.commits()));
        out.put("next steps", List.of(
                "backfill or age out the old payment rows, then delete the monolith's payments module",
                "orders still calls PaymentsApi; only the implementation behind it moved",
                "payments was extracted first because the monolith already called it outside the checkout "
                        + "transaction: no ACID guarantee was lost"));
        app.close();
        return out;
    }
}
