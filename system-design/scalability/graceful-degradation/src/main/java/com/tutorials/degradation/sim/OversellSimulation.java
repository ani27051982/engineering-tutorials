package com.tutorials.degradation.sim;

import com.tutorials.degradation.core.Rand;

/**
 * The inventory oversell risk of an approximate "in stock": one hot SKU sells out while the
 * page reads its stock from a cache that is refreshed every few seconds.
 *
 * <ul>
 *   <li>Cached stock at or above the safe threshold: the page says "in stock" and trusts it.</li>
 *   <li>Below the threshold but above 0: "limited, confirmed at checkout"; the buy button does
 *       a live, conditional reservation.</li>
 *   <li>Cached 0: not orderable.</li>
 * </ul>
 * With the checkout re-check, every order takes stock with a conditional decrement, so
 * nothing is oversold; the cost is customers refused at checkout. Without it, orders from
 * "in stock" pages take stock blindly and the last units are sold more than once.
 *
 * @author Animesh Kumar Dubey
 */
public final class OversellSimulation {

    /**
     * Result of one run.
     *
     * @param refreshSeconds   cache refresh interval
     * @param threshold        safe threshold
     * @param recheck          checkout re-check on
     * @param views            page views
     * @param inStockWhenGone  views that said "in stock" while live stock was 0 or less
     * @param sold             units sold (orders accepted)
     * @param oversold         units sold beyond the stock
     * @param refused          orders refused at checkout (re-check) or by the live check
     */
    public record Result(int refreshSeconds, int threshold, boolean recheck, int views, int inStockWhenGone,
                         int sold, int oversold, int refused) {
    }

    private OversellSimulation() {
    }

    /**
     * @param stock          units at the start
     * @param viewsPerSecond page views of the SKU per second
     * @param conversion     share of orderable views that try to buy one unit
     * @param seconds        duration
     * @param refreshSeconds cache refresh interval
     * @param threshold      safe threshold
     * @param recheck        checkout re-check on
     * @param seed           seed
     * @return the result
     */
    public static Result run(int stock, double viewsPerSecond, double conversion, int seconds, int refreshSeconds,
                             int threshold, boolean recheck, long seed) {
        Rand rand = new Rand(seed);
        long live = stock;
        long cached = stock;
        long nextRefresh = refreshSeconds * 1_000_000L;
        long t = 0;
        int views = 0;
        int lies = 0;
        int sold = 0;
        int refused = 0;
        long end = seconds * 1_000_000L;
        while (true) {
            t += rand.exponentialGapMicros(viewsPerSecond);
            if (t >= end) {
                break;
            }
            while (t >= nextRefresh) {
                cached = live;
                nextRefresh += refreshSeconds * 1_000_000L;
            }
            views++;
            boolean inStock = cached >= threshold;
            if (inStock && live <= 0) {
                lies++;
            }
            if (cached <= 0 || !rand.chance(conversion)) {
                continue;
            }
            boolean conditional = recheck || !inStock; // "limited" pages always check live
            if (conditional) {
                if (live >= 1) {
                    live--;
                    sold++;
                } else {
                    refused++;
                }
            } else {
                live--;
                sold++;
            }
        }
        return new Result(refreshSeconds, threshold, recheck, views, lies, sold, (int) Math.max(0, -live), refused);
    }
}
