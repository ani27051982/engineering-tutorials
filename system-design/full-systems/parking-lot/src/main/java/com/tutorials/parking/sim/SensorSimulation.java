package com.tutorials.parking.sim;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.alloc.CasAllocator;
import com.tutorials.parking.alloc.NearestEntranceStrategy;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.sensor.SensorService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bay sensors that sometimes lie, on a virtual clock: a 180-bay garage for four hours, every
 * sensor reporting every 30 seconds, and 0.3% of readings wrong for one reading (a glitch).
 * A car arrives about once a minute; about once an hour a car tailgates in without a ticket and
 * parks in a free bay. At 07:30 one sensor dies and reads "empty" for good. Two policies:
 * <ul>
 *   <li>trust every reading (the bug): an "empty" glitch frees a ticketed bay, the next car is
 *       sent there, and the bay is double-assigned;</li>
 *   <li>debounce (3 readings in a row) and let the ticket be the authority: a sensor may block
 *       a free bay (a car nobody assigned) but never frees a ticketed one; it raises an alert
 *       for an attendant instead.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SensorSimulation {

    private static final long SECOND = 1_000_000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long WINDOW = 240 * MINUTE;
    private static final int STUCK_BAY = 20;
    private static final long STUCK_FROM = 60 * MINUTE;

    /**
     * @param name     label
     * @param trustRaw act on single readings
     * @param confirm  readings in a row needed
     */
    public record Config(String name, boolean trustRaw, int confirm) {
    }

    /** @return the policies compared */
    public static List<Config> configs() {
        return List.of(new Config("trust every reading (bug)", true, 1), new Config("debounce 3, ticket wins", false, 3));
    }

    private final VirtualClock clock = new VirtualClock(RushSimulation.EPOCH_MILLIS);
    private final EventLoop loop = new EventLoop(clock);
    private final Rand rand;
    private final Garage g;
    private final SensorService sensors;
    private final boolean[] carPresent;
    private final long[] tailgatedAt;
    private final CasAllocator allocator = new CasAllocator(new NearestEntranceStrategy());
    private long readings;
    private long glitches;
    private long falseBlocks;
    private long tailgaters;
    private long tailgatersBlocked;
    private final Stats minutesToBlock = new Stats();
    private int seq;

    private SensorSimulation(Config cfg, long seed) {
        rand = new Rand(seed);
        g = new Garage(SiteLayout.uniform("s1", "Sensor Garage", new GeoPoint(52.0, 5.0), 2, SiteLayout.standardFloor()),
                clock, new EventBus());
        sensors = new SensorService(g, cfg.trustRaw(), cfg.confirm());
        carPresent = new boolean[g.size()];
        tailgatedAt = new long[g.size()];
    }

    /**
     * @param cfg  policy
     * @param seed seed
     * @return result row
     */
    public static Map<String, Object> run(Config cfg, long seed) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", cfg.name());
        m.putAll(new SensorSimulation(cfg, seed).go());
        return m;
    }

    /**
     * @param seed seed
     * @return one row per policy
     */
    public static List<Map<String, Object>> sweep(long seed) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Config c : configs()) {
            rows.add(run(c, seed));
        }
        return rows;
    }

    private Map<String, Object> go() {
        long t = 0;
        while ((t += (long) (rand.exp(1.0 / 60) * SECOND)) < WINDOW) {
            loop.at(t, this::arrive);
        }
        t = 0;
        while ((t += (long) (rand.exp(1.0 / 3_600) * SECOND)) < WINDOW) {
            loop.at(t, this::tailgate);
        }
        for (long s = 30 * SECOND; s < WINDOW; s += 30 * SECOND) {
            loop.at(s, this::sweepSensors);
        }
        loop.run();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("readings", readings);
        m.put("glitches", glitches);
        m.put("ticketedBaysFreedBySensor", sensors.releasedBySensor());
        m.put("doubleAssignedSpots", g.doubleAssignments());
        m.put("falseBlocks", falseBlocks);
        m.put("tailgaters", tailgaters);
        m.put("tailgatersBlocked", tailgatersBlocked);
        m.put("minutesToBlockTailgaterP50", Math.round(minutesToBlock.ms(0.5) / 6_000.0) / 10.0);
        m.put("attendantAlerts", sensors.mismatches());
        return m;
    }

    private void arrive() {
        String holder = "t" + (++seq);
        Allocation a = allocator.allocate(g, Vehicle.car("C" + seq), holder, SpotState.OCCUPIED);
        if (!a.ok()) {
            return;
        }
        int spot = a.spot();
        carPresent[spot] = true;
        loop.after((long) (rand.lognormal(90, 0.5) * MINUTE), () -> {
            g.release(spot, holder); // fails harmlessly if the bay was taken from this ticket
            g.vacate(spot, holder);
            carPresent[spot] = g.slot(spot).state() == SpotState.OCCUPIED; // another car may be in it
        });
    }

    private void tailgate() {
        List<Integer> free = new ArrayList<>();
        for (int i = 0; i < g.size(); i++) {
            if (g.slot(i).state() == SpotState.FREE && !carPresent[i]) {
                free.add(i);
            }
        }
        if (free.isEmpty()) {
            return;
        }
        int spot = free.get(rand.nextInt(free.size()));
        tailgaters++;
        carPresent[spot] = true;
        tailgatedAt[spot] = loop.now();
        loop.after((long) (rand.lognormal(60, 0.4) * MINUTE), () -> {
            carPresent[spot] = g.slot(spot).state() == SpotState.OCCUPIED;
            tailgatedAt[spot] = 0;
            sensors.reading(spot, false); // the bay reads empty from now on
        });
    }

    private void sweepSensors() {
        for (int i = 0; i < g.size(); i++) {
            readings++;
            boolean truth = carPresent[i];
            boolean glitch = rand.chance(0.003);
            if (glitch) {
                glitches++;
            }
            boolean says = truth != glitch;
            if (i == STUCK_BAY && loop.now() >= STUCK_FROM) {
                says = false; // this sensor died and reads empty from 07:30 on
            }
            String action = sensors.reading(i, says);
            if ("blocked".equals(action)) {
                if (!carPresent[i]) {
                    falseBlocks++;
                } else if (tailgatedAt[i] > 0) {
                    tailgatersBlocked++;
                    minutesToBlock.add(loop.now() - tailgatedAt[i]);
                    tailgatedAt[i] = 0;
                }
            }
        }
    }
}
