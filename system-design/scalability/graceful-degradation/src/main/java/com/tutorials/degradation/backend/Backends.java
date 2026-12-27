package com.tutorials.degradation.backend;

import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.Hashing;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.core.ServiceQueue;
import com.tutorials.degradation.model.Dependency;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The fake dependencies of the product page and the data behind them: catalogue, live
 * prices, live stock, reviews, recommendations, personalisation, ads, shipping and the cart.
 *
 * <p>Each call takes a log-normal latency from the dependency's spec, plus whatever the
 * {@link FaultSchedule} injects. Catalogue and inventory read the region's product
 * database, one {@link ServiceQueue} per shard, so their latency also includes the wait
 * behind other work on that shard; an overloaded shard makes every read of it slow. Live
 * prices and stock are mutable (price changes, sales) so the consistency examples can show
 * a stale read next to the truth. Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class Backends {

    /** Latency reported for a hung call: far beyond any timeout. */
    public static final long HANG_MICROS = 60_000_000L;

    /**
     * What one call did.
     *
     * @param latencyMicros time until it answered (or {@link #HANG_MICROS})
     * @param error         true if it failed (fast error or hang)
     * @param value         the live value when it succeeded
     */
    public record Sample(long latencyMicros, boolean error, Object value) {
    }

    private final Config cfg;
    private final Rand rand;
    private final FaultSchedule faults;
    private final Map<String, ServiceQueue[]> db = new LinkedHashMap<>();
    private final Map<String, Long> prices = new ConcurrentHashMap<>();
    private final Map<String, Integer> stock = new ConcurrentHashMap<>();
    private final Map<String, Integer> fallbackShard = new ConcurrentHashMap<>();

    /**
     * @param cfg              settings (specs, shards)
     * @param rand             randomness
     * @param faults           chaos schedule
     * @param dbUnitsPerSecond per region: throughput of each database shard
     */
    public Backends(Config cfg, Rand rand, FaultSchedule faults, Map<String, Double> dbUnitsPerSecond) {
        this.cfg = cfg;
        this.rand = rand;
        this.faults = faults;
        dbUnitsPerSecond.forEach((region, cap) -> {
            ServiceQueue[] shards = new ServiceQueue[cfg.shards];
            for (int i = 0; i < shards.length; i++) {
                shards[i] = new ServiceQueue(cap);
            }
            db.put(region, shards);
        });
    }

    /** @return the chaos schedule */
    public FaultSchedule faults() {
        return faults;
    }

    /**
     * Calls a dependency.
     *
     * @param d      dependency
     * @param region serving region
     * @param sku    product
     * @param user   user id (personalisation)
     * @param shard  database shard of the SKU
     * @param now    time the call starts
     * @return what happened
     */
    public Sample call(Dependency d, String region, String sku, String user, int shard, long now) {
        DependencySpec spec = cfg.spec(d);
        FaultSchedule.Effect f = faults.effect(region, d, shard, now);
        if (f.hang()) {
            return new Sample(HANG_MICROS, true, null);
        }
        if (rand.chance(f.errorRate())) {
            return new Sample(rand.logNormal(1_000, 0.3), true, null);
        }
        long latency = rand.logNormal(spec.medianMicros(), spec.sigma()) + f.addLatencyMicros();
        if (spec.dbUnits() > 0) {
            latency += shardQueue(region, shard).admit(now, spec.dbUnits());
        }
        return new Sample(latency, false, liveValue(d, region, sku, user));
    }

    /**
     * The expensive fallback: an aggregate "top sellers" query on the product database.
     *
     * @param region region
     * @param now    time it is issued
     * @return its latency (the database does the work even if the caller gives up)
     */
    public long topSellersQuery(String region, long now) {
        int s = fallbackShard.merge(region, 1, Integer::sum) % cfg.shards;
        return cfg.dbFallbackMicros + shardQueue(region, s).admit(now, cfg.dbFallbackUnits);
    }

    /**
     * @param region region
     * @param shard  shard
     * @return that shard's queue
     */
    public ServiceQueue shardQueue(String region, int shard) {
        ServiceQueue[] q = db.get(region);
        if (q == null) {
            throw new IllegalArgumentException("unknown region " + region);
        }
        return q[shard];
    }

    /**
     * @param region region
     * @param second whole second
     * @return the busiest shard's offered load in that second, as a fraction of capacity
     */
    public double dbUtilisation(String region, int second) {
        double max = 0;
        for (ServiceQueue q : db.get(region)) {
            max = Math.max(max, q.utilisation(second));
        }
        return max;
    }

    /**
     * @param d      dependency
     * @param region region
     * @param sku    product
     * @param user   user
     * @return the current live value
     */
    public Object liveValue(Dependency d, String region, String sku, String user) {
        long h = Hashing.fnv(sku);
        return switch (d) {
            case CATALOGUE -> catalogue(sku);
            case PRICE -> price(sku);
            case INVENTORY -> stock(sku);
            case REVIEWS -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("rating", (30 + Math.floorMod(h, 21)) / 10.0);
                m.put("count", Math.floorMod(h >>> 8, 5_000));
                yield m;
            }
            case RECOMMENDATIONS -> {
                List<String> recs = new ArrayList<>();
                for (int i = 1; i <= 4; i++) {
                    recs.add("sku-" + (1 + Math.floorMod(h * 31 + i * 7_919L, 5_000)));
                }
                yield recs;
            }
            case PERSONALISATION -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("segment", Math.floorMod(Hashing.fnv(user), 3) == 0 ? "new" : "returning");
                m.put("greeting", "Welcome back, " + user);
                yield m;
            }
            case ADS -> List.of("sku-" + (1 + Math.floorMod(h >>> 3, 900)), "sku-" + (1 + Math.floorMod(h >>> 5, 900)));
            case SHIPPING -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("days", 1 + Math.floorMod(h >>> 11, 2));
                m.put("label", "arrives in " + (1 + Math.floorMod(h >>> 11, 2)) + " days");
                yield m;
            }
            case CART -> "ok";
        };
    }

    /**
     * @param sku product
     * @return its catalogue entry
     */
    public static Map<String, Object> catalogue(String sku) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", "Product " + sku.replace("sku-", "#"));
        m.put("images", 1 + Math.floorMod(Hashing.fnv(sku) >>> 13, 6));
        return m;
    }

    /**
     * @param sku product
     * @return live price in minor units (a product whose price was never set has a fixed one
     *         computed from its SKU; looking it up stores nothing)
     */
    public long price(String sku) {
        Long set = prices.get(sku);
        return set != null ? set : 500 + Math.floorMod(Hashing.fnv(sku) >>> 17, 9_500L);
    }

    /**
     * @param sku        product
     * @param priceMinor new live price
     */
    public void setPrice(String sku, long priceMinor) {
        if (priceMinor <= 0) {
            throw new IllegalArgumentException("price must be > 0");
        }
        prices.put(sku, priceMinor);
    }

    /**
     * @param sku product
     * @return live units in stock (negative means oversold)
     */
    public int stock(String sku) {
        Integer set = stock.get(sku);
        return set != null ? set : defaultStock(sku);
    }

    private static int defaultStock(String sku) {
        return 200 + (int) Math.floorMod(Hashing.fnv(sku) >>> 23, 800L);
    }

    /**
     * @param sku   product
     * @param units new live stock
     */
    public void setStock(String sku, int units) {
        stock.put(sku, units);
    }

    /**
     * Conditional decrement: the only safe way to sell the last unit.
     *
     * @param sku product
     * @param qty units
     * @return true if there were enough and they were taken
     */
    public boolean tryReserve(String sku, int qty) {
        boolean[] ok = new boolean[1];
        stock.compute(sku, (s, v) -> {
            int have = v == null ? defaultStock(s) : v;
            ok[0] = have >= qty;
            return ok[0] ? Integer.valueOf(have - qty) : v;
        });
        return ok[0];
    }

    /**
     * Unconditional decrement: what a checkout that trusts the page's cached stock does.
     *
     * @param sku product
     * @param qty units
     * @return stock after (may be negative: oversold)
     */
    public int forceTake(String sku, int qty) {
        return stock.compute(sku, (s, v) -> (v == null ? defaultStock(s) : v) - qty);
    }

    /**
     * @param region region
     * @return the region's top sellers, computed offline (sku-1 is the most popular)
     */
    public static List<String> topSellers(String region) {
        return List.of("sku-1", "sku-2", "sku-3", "sku-4");
    }
}
