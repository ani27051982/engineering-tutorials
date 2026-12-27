package com.tutorials.degradation.engine;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.core.Hashing;
import com.tutorials.degradation.metrics.Metrics;
import com.tutorials.degradation.model.Dependency;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Checkout: the place where every shortcut the page took is paid back. The page may have
 * shown a stale price and an approximate "in stock"; checkout must read both strongly
 * before it takes money.
 *
 * <ul>
 *   <li>Read-only mode (write path down or switched off): refused with READ_ONLY. The monitor
 *       needs two failed probes to notice an outage, so checkout also calls the cart service
 *       itself before it takes stock or money, and refuses in the same way if that fails.</li>
 *   <li>The live price is read from the price service; if it cannot be read, refused with
 *       PRICE_UNAVAILABLE (never charge a price you could not confirm).</li>
 *   <li>If it differs from the price the page showed: PRICE_CHANGED, with the live price,
 *       and the customer confirms again. Without this re-validation the order is charged at
 *       the stale price (revenue lost when the price went up, an overcharge when it went
 *       down).</li>
 *   <li>Stock is taken with a conditional decrement; without the re-check it is taken
 *       blindly and the last units are sold twice.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CheckoutService {

    /** Outcome of a checkout. */
    public enum Result {
        /** Charged and stock taken. */
        CHARGED,
        /** The live price differs from the price shown; confirm again. */
        PRICE_CHANGED,
        /** Not enough stock. */
        OUT_OF_STOCK,
        /** Read-only mode, or the cart service did not take the order: nothing charged. */
        READ_ONLY,
        /** The price service did not answer: nothing charged. */
        PRICE_UNAVAILABLE
    }

    /**
     * What happened.
     *
     * @param result          outcome
     * @param shownPriceMinor price the page showed
     * @param livePriceMinor  live price (0 when it could not be read)
     * @param chargedMinor    amount charged per unit (0 when not charged)
     * @param stockAfter      live stock after the order (negative: oversold)
     */
    public record Outcome(Result result, long shownPriceMinor, long livePriceMinor, long chargedMinor, int stockAfter) {

        /** @return a JSON-ready map */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("result", result.name());
            m.put("shownPriceMinor", shownPriceMinor);
            m.put("livePriceMinor", livePriceMinor);
            m.put("chargedMinor", chargedMinor);
            m.put("stockAfter", stockAfter);
            return m;
        }
    }

    private final Config cfg;
    private final PageService pages;
    private final Backends backends;
    private final Map<Result, java.util.concurrent.atomic.LongAdder> counts = new java.util.EnumMap<>(Result.class);

    /**
     * @param cfg   settings (re-validation switches)
     * @param pages the page service (for read-only mode)
     */
    public CheckoutService(Config cfg, PageService pages) {
        this.cfg = cfg;
        this.pages = pages;
        this.backends = pages.backends();
        for (Result r : Result.values()) {
            counts.put(r, new java.util.concurrent.atomic.LongAdder());
        }
    }

    /**
     * @param region          serving region
     * @param sku             product
     * @param qty             units
     * @param shownPriceMinor price the page showed
     * @param now             current time
     * @return the outcome
     */
    public Outcome checkout(String region, String sku, int qty, long shownPriceMinor, long now) {
        if (qty < 1 || qty > 100) {
            throw new IllegalArgumentException("qty must be 1 to 100");
        }
        Outcome o = decide(region, sku, qty, shownPriceMinor, now);
        counts.get(o.result()).increment();
        return o;
    }

    private Outcome decide(String region, String sku, int qty, long shown, long now) {
        if (!pages.writable(region)) {
            return new Outcome(Result.READ_ONLY, shown, 0, 0, backends.stock(sku));
        }
        long live = 0;
        if (cfg.revalidateAtCheckout) {
            DependencySpec spec = cfg.spec(Dependency.PRICE);
            Backends.Sample s = backends.call(Dependency.PRICE, region, sku, "checkout",
                    Hashing.shard(sku, cfg.shards), now);
            if (s.error() || s.latencyMicros() > spec.timeoutMicros()) {
                return new Outcome(Result.PRICE_UNAVAILABLE, shown, 0, 0, backends.stock(sku));
            }
            live = (Long) s.value();
            if (live != shown) {
                return new Outcome(Result.PRICE_CHANGED, shown, live, 0, backends.stock(sku));
            }
        } else {
            live = backends.price(sku); // for the report only: the charge below ignores it
        }
        Backends.Sample cart = backends.call(Dependency.CART, region, sku, "checkout",
                Hashing.shard(sku, cfg.shards), now);
        if (cart.error() || cart.latencyMicros() > cfg.spec(Dependency.CART).timeoutMicros()) {
            return new Outcome(Result.READ_ONLY, shown, live, 0, backends.stock(sku));
        }
        if (cfg.recheckStockAtCheckout) {
            if (!backends.tryReserve(sku, qty)) {
                return new Outcome(Result.OUT_OF_STOCK, shown, live, 0, backends.stock(sku));
            }
            return new Outcome(Result.CHARGED, shown, live, shown, backends.stock(sku));
        }
        int after = backends.forceTake(sku, qty);
        return new Outcome(Result.CHARGED, shown, live, shown, after);
    }

    /**
     * @param m registry to expose {@code checkout_total} on
     */
    public void registerMetrics(Metrics m) {
        m.computed("checkout_total", "counter", "Checkouts by result", () -> {
            java.util.List<Metrics.Sample> out = new java.util.ArrayList<>();
            counts.forEach((r, c) -> out.add(new Metrics.Sample(Map.of("result", r.name().toLowerCase(
                    java.util.Locale.ROOT)), c.sum())));
            return out;
        });
    }
}
