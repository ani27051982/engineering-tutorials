package com.tutorials.parking.search;

import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.events.OccupancyEvent;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The central "find a garage near me with a free EV spot" service. It owns no spots: it is a
 * read model built from the occupancy events of every partition, so it is eventually
 * consistent. What it shows lags reality by the feed delay, and the driver's drive adds more:
 * by the time a driver arrives, the spots shown may be gone.
 *
 * <p>Two mitigations, both measured in the multi-site example:
 * <ul>
 *   <li><b>Safety margin.</b> Recommend a site only if it shows more free spots than it is
 *       expected to lose before the driver gets there:
 *       {@code margin = ceil(fill rate x (feed lag + drive time))}, the fill rate estimated from
 *       the recent events of that site and type.</li>
 *   <li><b>Reserve on search.</b> Turn the search into a reservation (a HELD spot at the site,
 *       strongly consistent there), at the price of holds that go unused.</li>
 * </ul>
 * Events are applied per (site, floor, type) only if newer than what is held, so a late or
 * repeated event never moves a count backwards.
 *
 * @author Animesh Kumar Dubey
 */
public final class SearchService {

    private static final int TYPES = SpotType.values().length;

    /**
     * One search result.
     *
     * @param siteId     site
     * @param name       name
     * @param distanceKm distance from the driver
     * @param free       free spots of the type, as last heard
     * @param margin     spots the margin keeps back
     * @param ageSeconds seconds since the latest applied event of that site
     * @param recommended free beyond the margin
     */
    public record Hit(String siteId, String name, double distanceKm, int free, int margin, long ageSeconds,
                      boolean recommended) {
    }

    private static final class Site {
        final SiteLayout layout;
        final int[][] free; // [floor][type]
        final long[][] seq;
        final Deque<long[]>[] history; // per type: {atMillis, freeTotal}
        long lastEventMillis;

        @SuppressWarnings("unchecked")
        Site(SiteLayout l) {
            layout = l;
            free = new int[l.floors()][];
            seq = new long[l.floors()][TYPES];
            for (int f = 0; f < l.floors(); f++) {
                free[f] = l.counts()[f].clone();
            }
            history = new Deque[TYPES];
            for (int t = 0; t < TYPES; t++) {
                history[t] = new ArrayDeque<>();
            }
        }

        int freeOf(SpotType t) {
            int n = 0;
            for (int[] f : free) {
                n += f[t.ordinal()];
            }
            return n;
        }
    }

    private final Map<String, Site> sites = new ConcurrentHashMap<>();
    private final long fillWindowMillis;

    /**
     * @param fillWindowMillis how far back the fill rate looks (10 minutes in the examples)
     */
    public SearchService(long fillWindowMillis) {
        this.fillWindowMillis = fillWindowMillis;
    }

    /**
     * Registers a site (from the site catalogue).
     *
     * @param l layout
     */
    public void register(SiteLayout l) {
        sites.put(l.id(), new Site(l));
    }

    /**
     * Applies an occupancy event (late and repeated events are harmless).
     *
     * @param e event
     */
    public void ingest(OccupancyEvent e) {
        Site s = sites.get(e.siteId());
        if (s == null) {
            return;
        }
        synchronized (s) {
            int t = e.type().ordinal();
            if (e.seq() <= s.seq[e.floor()][t]) {
                return;
            }
            s.seq[e.floor()][t] = e.seq();
            s.free[e.floor()][t] = e.free();
            s.lastEventMillis = Math.max(s.lastEventMillis, e.atMillis());
            Deque<long[]> h = s.history[t];
            h.addLast(new long[] {e.atMillis(), s.freeOf(e.type())});
            while (h.size() > 2 && h.peekFirst()[0] < e.atMillis() - fillWindowMillis) {
                h.removeFirst();
            }
        }
    }

    /**
     * Spots per minute a site has been losing for a type (0 if it is emptying).
     *
     * @param siteId    site
     * @param type      type
     * @param nowMillis now
     * @return net fill rate per minute
     */
    public double fillPerMinute(String siteId, SpotType type, long nowMillis) {
        Site s = sites.get(siteId);
        synchronized (s) {
            Deque<long[]> h = s.history[type.ordinal()];
            if (h.size() < 2) {
                return 0;
            }
            long[] first = h.peekFirst();
            long[] last = h.peekLast();
            double minutes = Math.max(1.0, (nowMillis - first[0]) / 60_000.0);
            return Math.max(0, (first[1] - last[1]) / minutes);
        }
    }

    /**
     * Garages near a point with a free spot of a type.
     *
     * @param from          driver position
     * @param type          spot type wanted
     * @param limit         results
     * @param nowMillis     now
     * @param feedLagMillis how late the feed is believed to be (p95 lag from metrics)
     * @param kmPerMinute   driving speed for the drive-time estimate
     * @param useMargin     apply the safety margin
     * @return nearest first, recommended or not
     */
    public List<Hit> nearest(GeoPoint from, SpotType type, int limit, long nowMillis, long feedLagMillis,
                             double kmPerMinute, boolean useMargin) {
        List<Hit> out = new ArrayList<>();
        for (Site s : sites.values()) {
            if (s.layout.capacity(type) == 0) {
                continue;
            }
            double km = from.km(s.layout.location());
            int free;
            long age;
            synchronized (s) {
                free = s.freeOf(type);
                age = s.lastEventMillis == 0 ? 0 : Math.max(0, (nowMillis - s.lastEventMillis) / 1000);
            }
            int margin = 0;
            if (useMargin) {
                double minutes = feedLagMillis / 60_000.0 + km / kmPerMinute;
                margin = (int) Math.ceil(fillPerMinute(s.layout.id(), type, nowMillis) * minutes);
            }
            out.add(new Hit(s.layout.id(), s.layout.name(), Math.round(km * 100) / 100.0, free, margin, age,
                    free > margin));
        }
        out.sort(Comparator.comparingDouble(Hit::distanceKm).thenComparing(Hit::siteId));
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /**
     * @param h hit
     * @return JSON view
     */
    public static Map<String, Object> view(Hit h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("site", h.siteId());
        m.put("name", h.name());
        m.put("distanceKm", h.distanceKm());
        m.put("free", h.free());
        m.put("margin", h.margin());
        m.put("ageSeconds", h.ageSeconds());
        m.put("recommended", h.recommended());
        return m;
    }
}
