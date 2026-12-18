package com.tutorials.parking.sim;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.search.SearchService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Find a garage near me with a free EV spot", on a virtual clock. Forty garages (16 EV bays
 * each) in a 12 km square fill up during a busy morning: walk-in EV drivers arrive at each
 * garage and most parked cars stay for hours (median 4 hours). Drivers who search are sent to the
 * nearest garage the central index recommends, drive there at 30 km/h, and either park or find
 * the EV bays taken. The index hears about each garage only through occupancy events that
 * arrive after the feed lag, so it is eventually consistent; the question is how stale is too
 * stale and what to do about it.
 *
 * <p>Mitigations compared: a safety margin (do not recommend a garage whose free count would be
 * used up by its recent fill rate during feed lag plus drive time) and reserve-on-search (the
 * search holds a bay at the garage's own service, which is strongly consistent for its site,
 * before sending the driver).
 *
 * @author Animesh Kumar Dubey
 */
public final class SearchStalenessSimulation {

    private static final long SECOND = 1_000_000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long WINDOW = 180 * MINUTE;
    private static final double KM_PER_MINUTE = 0.5;
    private static final int GARAGES = 40;

    /**
     * @param lagSeconds feed lag
     * @param margin     apply the safety margin
     * @param reserve    hold a bay at search time
     */
    public record Config(int lagSeconds, boolean margin, boolean reserve) {
        /** @return label */
        public String label() {
            return "lag " + lagSeconds + " s" + (reserve ? ", reserve on search" : margin ? ", margin" : "");
        }
    }

    /** @return the rows of the example */
    public static List<Config> configs() {
        return List.of(new Config(5, false, false), new Config(5, true, false), new Config(120, false, false),
                new Config(120, true, false), new Config(600, false, false), new Config(600, true, false),
                new Config(600, false, true));
    }

    private final Config cfg;
    private final VirtualClock clock = new VirtualClock(RushSimulation.EPOCH_MILLIS);
    private final EventLoop loop = new EventLoop(clock);
    private final Rand rand;
    private final SearchService search = new SearchService(10 * 60_000L);
    private final List<Garage> garages = new ArrayList<>();
    private final GeoPoint centre = new GeoPoint(52.0, 5.0);
    private long searches;
    private long parked;
    private long arrivedFull;
    private long noResult;
    private long reserveFailedOver;
    private double driveMinutes;
    private double heldSpotMinutes;
    private int seq;

    private SearchStalenessSimulation(Config cfg, long seed) {
        this.cfg = cfg;
        this.rand = new Rand(seed);
        Rand place = new Rand(seed + 1);
        for (int i = 0; i < GARAGES; i++) {
            SiteLayout l = SiteLayout.uniform("g" + (i + 1), "Garage " + (i + 1),
                    centre.offsetKm(place.uniform(-6, 6), place.uniform(-6, 6)), 2, SiteLayout.standardFloor());
            EventBus bus = new EventBus();
            long lag = cfg.lagSeconds() * SECOND;
            bus.subscribe(e -> loop.after(lag, () -> search.ingest(e)));
            garages.add(new Garage(l, clock, bus));
            search.register(l);
        }
    }

    /**
     * @param cfg  settings
     * @param seed seed
     * @return the result row
     */
    public static Map<String, Object> run(Config cfg, long seed) {
        return new SearchStalenessSimulation(cfg, seed).go();
    }

    private Map<String, Object> go() {
        for (Garage g : garages) {
            int initially = 6 + rand.nextInt(5); // 6 to 10 of 16 bays taken at 06:30
            for (int k = 0; k < initially; k++) {
                int spot = claim(g, SpotState.OCCUPIED, "night-" + (++seq));
                String holder = g.slot(spot).holder();
                loop.at((long) (rand.uniform(30, 600) * MINUTE), () -> g.release(spot, holder));
            }
            long t = 0;
            while ((t += (long) (rand.exp(1.0 / 3_600) * SECOND)) < WINDOW) {
                loop.at(t, () -> walkIn(g));
            }
        }
        long t = 0;
        while ((t += (long) (rand.exp(1.0 / 40) * SECOND)) < WINDOW) {
            GeoPoint from = centre.offsetKm(rand.uniform(-6, 6), rand.uniform(-6, 6));
            loop.at(t, () -> searchAndDrive(from));
        }
        loop.run();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", cfg.label());
        m.put("lagSeconds", cfg.lagSeconds());
        m.put("margin", cfg.margin());
        m.put("reserveOnSearch", cfg.reserve());
        m.put("searches", searches);
        m.put("parked", parked);
        m.put("arrivedToFullLot", arrivedFull);
        m.put("arrivedToFullPct", pct(arrivedFull, parked + arrivedFull));
        m.put("noGarageRecommended", noResult);
        m.put("meanDriveMinutes", parked + arrivedFull == 0 ? 0.0
                : Math.round(driveMinutes / (parked + arrivedFull) * 10) / 10.0);
        m.put("heldBayMinutes", Math.round(heldSpotMinutes));
        if (cfg.reserve()) {
            m.put("searchesMovedToNextGarage", reserveFailedOver);
        }
        return m;
    }

    private static double pct(long a, long b) {
        return b == 0 ? 0.0 : Math.round(a * 1000.0 / b) / 10.0;
    }

    /** Claims a free EV bay, or returns -1. */
    private int claim(Garage g, SpotState state, String holder) {
        for (int f = 0; f < g.layout().floors(); f++) {
            for (int i : g.spotsOn(f, SpotType.EV)) {
                var s = g.slot(i);
                if (s.state() == SpotState.FREE && g.compareAndSet(i, s, state, holder)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void park(Garage g, int spot) {
        String holder = g.slot(spot).holder();
        loop.after((long) (rand.lognormal(240, 0.4) * MINUTE), () -> g.release(spot, holder));
    }

    private void walkIn(Garage g) {
        int spot = claim(g, SpotState.OCCUPIED, "walk-" + (++seq));
        if (spot >= 0) {
            park(g, spot);
        }
    }

    private void searchAndDrive(GeoPoint from) {
        searches++;
        String driver = "search-" + (++seq);
        List<SearchService.Hit> hits = search.nearest(from, SpotType.EV, 12, clock.nowMillis(),
                cfg.lagSeconds() * 1000L, KM_PER_MINUTE, cfg.margin());
        Garage target = null;
        int held = -1;
        for (SearchService.Hit h : hits) {
            if (!h.recommended()) {
                continue;
            }
            Garage g = garage(h.siteId());
            if (cfg.reserve()) {
                held = claim(g, SpotState.HELD, driver);
                if (held < 0) {
                    reserveFailedOver++;
                    continue;
                }
            }
            target = g;
            break;
        }
        if (target == null) {
            noResult++;
            return;
        }
        Garage g = target;
        int hold = held;
        double minutes = 2 + from.km(g.layout().location()) / KM_PER_MINUTE;
        loop.after((long) (minutes * MINUTE), () -> {
            driveMinutes += minutes;
            if (hold >= 0) {
                heldSpotMinutes += minutes;
                var s = g.slot(hold);
                g.compareAndSet(hold, s, SpotState.OCCUPIED, driver);
                parked++;
                park(g, hold);
                return;
            }
            int spot = claim(g, SpotState.OCCUPIED, driver);
            if (spot < 0) {
                arrivedFull++;
            } else {
                parked++;
                park(g, spot);
            }
        });
    }

    private Garage garage(String id) {
        for (Garage g : garages) {
            if (g.id().equals(id)) {
                return g;
            }
        }
        throw new IllegalArgumentException(id);
    }

    /**
     * @param seed seed
     * @return one row per configuration
     */
    public static List<Map<String, Object>> sweep(long seed) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Config c : configs()) {
            rows.add(run(c, seed));
        }
        return rows;
    }
}
