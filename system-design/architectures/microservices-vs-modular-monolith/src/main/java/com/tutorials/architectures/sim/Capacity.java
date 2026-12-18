package com.tutorials.architectures.sim;

import com.tutorials.architectures.sim.Simulation.Architecture;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The deployments the simulation runs, and a capacity calculator built from the same cost
 * model: how many cores, instances, database cores and connections each architecture needs
 * for a given peak rate, and how busy the hottest stock row gets. The calculator is the
 * back-of-the-envelope version of the simulation (no queueing, no failures); the README's
 * capacity plan and its 10x / 100x table come from it.
 *
 * @author Animesh Kumar Dubey
 */
public final class Capacity {

    /**
     * One deployable unit.
     *
     * @param name     unit name
     * @param cores    cores per instance
     * @param threads  worker threads per instance (the gateway is asynchronous: in-flight requests)
     * @param queue    accept queue per instance
     * @param conns    database connections per instance
     * @param memoryGb memory per instance
     * @param db       its database, or null
     * @param dbCores  cores of that database
     * @param min      minimum instances (high availability)
     */
    public record UnitSpec(String name, int cores, int threads, int queue, int conns, double memoryGb, String db,
                           int dbCores, int min) {
    }

    /** CPU target the autoscaler and the plan aim for. */
    public static final double TARGET = 0.6;
    /** A database node bigger than this is split into shards (or the data is partitioned). */
    public static final int MAX_DB_CORES_PER_NODE = 32;

    private Capacity() {
    }

    /**
     * @param a an architecture
     * @return its units at the start of the run
     */
    public static List<UnitSpec> specs(Architecture a) {
        if (a != Architecture.MICROSERVICES) {
            return List.of(new UnitSpec("monolith", 4, 200, 100, 20, 2.0, "shop-db", 16, 3));
        }
        return List.of(
                new UnitSpec("gateway", 1, 4096, 0, 0, 0.5, null, 0, 2),
                new UnitSpec("catalog", 2, 200, 100, 10, 1.0, "catalog-db", 8, 4),
                new UnitSpec("cart", 1, 200, 100, 8, 0.5, "cart-db", 2, 2),
                new UnitSpec("inventory", 1, 200, 100, 8, 0.5, "inventory-db", 2, 2),
                new UnitSpec("payments", 1, 200, 100, 8, 0.5, "payments-db", 2, 2),
                new UnitSpec("orders", 1, 200, 100, 8, 0.5, "orders-db", 4, 2));
    }

    /**
     * CPU and database time per request, by unit and by database (milliseconds), following
     * the simulation's flows step by step.
     *
     * @param a    the architecture
     * @param kind "read", "cart" or "checkout"
     * @param c    costs
     * @return "cpu:&lt;unit&gt;" and "db:&lt;database&gt;" to milliseconds
     */
    public static Map<String, Double> demand(Architecture a, String kind, CostModel c) {
        Map<String, Double> m = new LinkedHashMap<>();
        if (a != Architecture.MICROSERVICES) {
            switch (kind) {
                case "read" -> {
                    add(m, "cpu:monolith", c.parseCpu() + c.productCpu());
                    add(m, "db:shop-db", c.productDb());
                }
                case "cart" -> {
                    add(m, "cpu:monolith", c.parseCpu() + c.cartAddCpu());
                    add(m, "db:shop-db", c.validateDb() + c.cartWriteDb());
                }
                default -> {
                    add(m, "cpu:monolith", c.parseCpu() + c.checkoutCpu());
                    add(m, "db:shop-db", c.cartReadDb() + c.pricesDb() + 2 * c.paymentDb() + c.monolithTxDb());
                }
            }
            return m;
        }
        long in = c.calleeSerCpu();
        long out = c.callerSerCpu();
        add(m, "cpu:gateway", c.gatewayCpu() + out);
        switch (kind) {
            case "read" -> {
                add(m, "cpu:catalog", in + c.productCpu());
                add(m, "db:catalog-db", c.productDb());
            }
            case "cart" -> {
                add(m, "cpu:cart", in + c.cartAddCpu() + out);
                add(m, "cpu:catalog", 2 * in);
                add(m, "db:cart-db", c.cartWriteDb());
                add(m, "db:catalog-db", c.validateDb());
            }
            default -> {
                add(m, "cpu:orders", in + c.checkoutCpu() + 6 * out);
                add(m, "cpu:cart", 2 * (in + 200));
                add(m, "cpu:catalog", in + 200);
                add(m, "cpu:inventory", 2 * in + 500);
                add(m, "cpu:payments", in + 300);
                add(m, "db:orders-db", 7 * c.orderWriteDb()); // order + saga log: 7 local commits
                add(m, "db:cart-db", c.cartReadDb() + c.cartWriteDb());
                add(m, "db:catalog-db", c.pricesDb());
                add(m, "db:inventory-db", c.reserveDb() + c.stockCommitDb());
                add(m, "db:payments-db", 2 * c.paymentDb());
            }
        }
        return m;
    }

    private static void add(Map<String, Double> m, String k, double micros) {
        m.merge(k, micros / 1000.0, Double::sum);
    }

    /** @return network calls per checkout in the microservices (gateway to orders, then six) */
    public static int hopsPerCheckout() {
        return 7;
    }

    /**
     * Probability that one order touches the hottest SKU (1 to 3 lines, each a Zipf(1.0) draw
     * over 200 SKUs, as in the simulation).
     *
     * @return the probability
     */
    public static double hottestSkuShare() {
        double h = 0;
        for (int i = 1; i <= Simulation.SKUS; i++) {
            h += 1.0 / i;
        }
        double p1 = 1 / h;
        double touch = 0;
        for (int k = 1; k <= 3; k++) {
            touch += (1 - Math.pow(1 - p1, k)) / 3;
        }
        return touch;
    }

    /**
     * How long a checkout holds a stock row lock.
     *
     * @param a the architecture
     * @param c costs
     * @return milliseconds
     */
    public static double rowLockMs(Architecture a, CostModel c) {
        return a == Architecture.MICROSERVICES ? (c.reserveDb() + c.stockCommitDb()) / 1000.0
                : c.monolithTxDb() / 1000.0;
    }

    /**
     * The capacity plan for a peak rate with the lesson's request mix.
     *
     * @param a   the architecture
     * @param rps peak requests per second
     * @param c   costs
     * @return the plan (units, databases, totals, the hot row)
     */
    public static Map<String, Object> plan(Architecture a, double rps, CostModel c) {
        Map<String, Double> perSec = new TreeMap<>();
        double[] shares = {Simulation.READS, Simulation.CARTS, 1 - Simulation.READS - Simulation.CARTS};
        String[] kinds = {"read", "cart", "checkout"};
        for (int i = 0; i < kinds.length; i++) {
            for (Map.Entry<String, Double> e : demand(a, kinds[i], c).entrySet()) {
                perSec.merge(e.getKey(), e.getValue() * rps * shares[i] / 1000.0, Double::sum); // busy cores
            }
        }
        List<Object> units = new ArrayList<>();
        int appCores = 0;
        int processes = 0;
        double memory = 0;
        int totalConns = 0;
        int busiestDbConns = 0;
        Map<String, Integer> connsPerDb = new TreeMap<>();
        for (UnitSpec u : specs(a)) {
            double busy = perSec.getOrDefault("cpu:" + u.name(), 0.0);
            int instances = Math.max(u.min(), (int) Math.ceil(busy / TARGET / u.cores()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("unit", u.name());
            row.put("busy_cores", round2(busy));
            row.put("instances", instances);
            row.put("cores", instances * u.cores());
            units.add(row);
            appCores += instances * u.cores();
            processes += instances;
            memory += instances * u.memoryGb();
            if (u.db() != null) {
                connsPerDb.merge(u.db(), instances * u.conns(), Integer::sum);
                totalConns += instances * u.conns();
            }
        }
        List<Object> dbs = new ArrayList<>();
        int dbCores = 0;
        for (UnitSpec u : specs(a)) {
            if (u.db() == null) {
                continue;
            }
            double busy = perSec.getOrDefault("db:" + u.db(), 0.0);
            int need = Math.max(u.dbCores(), (int) Math.ceil(busy / TARGET));
            int shards = (int) Math.ceil(need / (double) MAX_DB_CORES_PER_NODE);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("database", u.db());
            row.put("busy_cores", round2(busy));
            row.put("cores", need);
            row.put("shards", shards);
            row.put("connections", connsPerDb.get(u.db()));
            dbs.add(row);
            dbCores += need;
            processes += shards;
            busiestDbConns = Math.max(busiestDbConns, connsPerDb.get(u.db()));
        }
        double checkoutsPerSec = rps * shares[2];
        double hot = checkoutsPerSec * hottestSkuShare() * rowLockMs(a, c) / 1000.0;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("architecture", a.label());
        m.put("rps", (long) rps);
        m.put("units", units);
        m.put("databases", dbs);
        m.put("app_cores", appCores);
        m.put("db_cores", dbCores);
        m.put("processes", processes);
        m.put("memory_gb", round2(memory));
        m.put("connections", totalConns);
        m.put("busiest_db_connections", busiestDbConns);
        m.put("hot_row_utilization", round2(hot));
        m.put("hot_row_ok", hot < 0.7);
        return m;
    }

    static double round2(double x) {
        return Math.round(x * 100.0) / 100.0;
    }
}
