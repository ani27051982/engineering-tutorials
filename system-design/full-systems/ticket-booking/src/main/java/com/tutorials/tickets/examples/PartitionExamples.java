// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import static com.tutorials.tickets.examples.World.SEC;

import com.tutorials.tickets.catalog.City;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.core.Rand;
import com.tutorials.tickets.core.Scheduler;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.metrics.LatencyHistogram;
import com.tutorials.tickets.routing.ShowRouter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * Worked example 4: partitioning by show (and by city for bookings), moving partitions
 * when a node joins, and isolating a hot show on its own nodes, split by section.
 *
 * @author Animesh Kumar Dubey
 */
final class PartitionExamples {

    private PartitionExamples() {
    }

    static Map<String, Object> run() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("placement", placement());
        out.put("addNode", addNode());
        out.put("hotShowSplit", split());
        out.put("hotShowQueues", queues());
        return out;
    }

    private static Map<String, Object> placement() {
        World w = new World();
        Map<String, Integer> showsPerNode = new TreeMap<>();
        for (Show s : w.catalog.shows()) {
            showsPerNode.merge(w.router.nodeFor(w.router.unitKey(s.id(), 0, 1)), 1, Integer::sum);
        }
        Map<String, String> bookingShards = new LinkedHashMap<>();
        for (City c : w.catalog.cities()) {
            bookingShards.put(c.id(), ShowRouter.bookingShard(c.region()));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partitions", w.router.partitions());
        m.put("partitionsPerNode", w.router.partitionsPerNode());
        m.put("showsPerNode", showsPerNode);
        m.put("examples", List.of(
                "shw-mum-1 -> partition " + w.router.partition("shw-mum-1") + " -> " + w.router.nodeFor("shw-mum-1"),
                "shw-del-13 -> partition " + w.router.partition("shw-del-13") + " -> "
                        + w.router.nodeFor("shw-del-13"),
                "shw-concert -> pinned -> " + w.router.nodeFor("shw-concert")));
        m.put("bookingShardByCity", bookingShards);
        return m;
    }

    private static Map<String, Object> addNode() {
        World w = new World();
        int held = 0;
        int u = 0;
        for (Show s : w.catalog.shows()) {
            if (s.hot()) {
                continue;
            }
            for (String seat : List.of("A1", "A2", "C9", "J3")) {
                if (w.holds.hold(s.id(), List.of(seat), "u" + (u++), 0).outcome() == HoldService.Outcome.HELD) {
                    held++;
                }
            }
        }
        Map<String, Integer> before = w.holds.holdsPerNode();
        int partitionsMoved = w.router.addNode("hold-5");
        int unitsMoved = w.holds.rebalance();
        Map<String, Integer> after = w.holds.holdsPerNode();
        // a hold made before the move still guards its seat on the new owner
        String moved = null;
        for (Show s : w.catalog.shows()) {
            if (!s.hot() && w.router.nodeFor(s.id()).equals("hold-5")) {
                moved = s.id();
                break;
            }
        }
        HoldService.HoldResult again = w.holds.hold(moved, List.of("A1"), "u-late", SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("holdsBefore", held);
        m.put("holdsPerNodeBefore", before);
        m.put("partitionsMoved", partitionsMoved);
        m.put("partitionsPerNodeAfter", w.router.partitionsPerNode());
        m.put("unitsMoved", unitsMoved);
        m.put("holdsPerNodeAfter", after);
        m.put("liveHoldsAfter", w.holds.liveHolds(SEC));
        m.put("check", moved + " moved to hold-5; A1 asked for again: " + again.outcome() + " " + again.conflicts());
        return m;
    }

    private static Map<String, Object> split() {
        World w = new World();
        List<String> hot = List.of("hold-hot-1", "hold-hot-2", "hold-hot-3", "hold-hot-4");
        w.router.pin("shw-concert", 4, hot);
        w.holds.rebalance();
        int rows = w.catalog.screenOf("shw-concert").rows().size();
        List<Object> slices = new ArrayList<>();
        for (int s = 0; s < 4; s++) {
            int firstRow = s * rows / 4;
            int lastRow = (s + 1) * rows / 4 - 1;
            String key = w.router.unitKey("shw-concert", firstRow, rows);
            slices.add(key + ": sections " + (firstRow / 20 + 1) + "-" + (lastRow / 20 + 1) + " on "
                    + w.router.nodeFor(key));
        }
        HoldService.HoldResult ok = w.holds.hold("shw-concert", List.of("S030-R01-12", "S030-R01-13"), "u1", 0);
        HoldService.HoldResult cross = w.holds.hold("shw-concert", List.of("S025-R20-25", "S026-R01-1"), "u2", 0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slices", slices);
        m.put("holdInOneSection", ok.outcome().name());
        m.put("holdAcrossSlices", cross.outcome() + ": " + cross.detail());
        m.put("holdsPerNode", w.holds.holdsPerNode());
        return m;
    }

    /** A single-threaded hold node (like one Redis shard): one queue, 20 us per operation. */
    private static Map<String, Object> queues() {
        long serviceMicros = 20;
        double hotOpsPerSec = 60_000;
        double cinemaOpsPerNode = 1_500;
        long durationMicros = 2 * SEC;
        List<Object> rows = new ArrayList<>();
        for (String placement : List.of("shared node", "own node", "own nodes, split in 4 by section")) {
            Scheduler s = new Scheduler();
            Map<String, NodeQ> nodes = new LinkedHashMap<>();
            LatencyHistogram hotLat = new LatencyHistogram(1 << 20);
            LatencyHistogram cinemaLat = new LatencyHistogram(1 << 20);
            SplittableRandom rnd = new SplittableRandom(18143);
            List<String> cinemaNodes = List.of("hold-1", "hold-2", "hold-3", "hold-4");
            List<String> hotNodes = switch (placement) {
                case "shared node" -> List.of("hold-2");
                case "own node" -> List.of("hold-hot-1");
                default -> List.of("hold-hot-1", "hold-hot-2", "hold-hot-3", "hold-hot-4");
            };
            for (String n : cinemaNodes) {
                nodes.put(n, new NodeQ(s, serviceMicros));
                arrivals(s, rnd.split(), cinemaOpsPerNode, durationMicros, nodes.get(n), cinemaLat);
            }
            for (String n : hotNodes) {
                nodes.computeIfAbsent(n, k -> new NodeQ(s, serviceMicros));
                arrivals(s, rnd.split(), hotOpsPerSec / hotNodes.size(), durationMicros, nodes.get(n), hotLat);
            }
            while (s.runNext()) {
                // run to the end, queues drained
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("placement", placement);
            double busiest = 0;
            for (NodeQ q : nodes.values()) {
                busiest = Math.max(busiest, q.busyMicros / (double) durationMicros);
            }
            m.put("busiestNodeLoad", World.round(busiest, 2));
            m.put("hotP50Ms", World.round(hotLat.percentileMicros(0.50) / 1000.0, 2));
            m.put("hotP99Ms", World.round(hotLat.percentileMicros(0.99) / 1000.0, 2));
            m.put("otherShowsP50Ms", World.round(cinemaLat.percentileMicros(0.50) / 1000.0, 2));
            m.put("otherShowsP99Ms", World.round(cinemaLat.percentileMicros(0.99) / 1000.0, 2));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", "each hold node runs one operation at a time, 20 us each (50,000 per second); the hot show "
                + "sends 60,000 operations per second for 2 s, every other node serves 1,500 per second of "
                + "cinema shows");
        out.put("rows", rows);
        return out;
    }

    private static void arrivals(Scheduler s, SplittableRandom rnd, double ratePerSec, long until, NodeQ q,
                                 LatencyHistogram lat) {
        long t = Rand.exponentialMicros(rnd, 1 / ratePerSec);
        if (t > until) {
            return;
        }
        s.at(t, new Runnable() {
            @Override
            public void run() {
                q.submit(lat);
                long next = s.now() + Math.max(1, Rand.exponentialMicros(rnd, 1 / ratePerSec));
                if (next <= until) {
                    s.at(next, this);
                }
            }
        });
    }

    private static final class NodeQ {
        private final Scheduler s;
        private final long service;
        private final Deque<long[]> waiting = new ArrayDeque<>();
        private final Deque<LatencyHistogram> who = new ArrayDeque<>();
        private boolean busy;
        private long busyMicros;

        NodeQ(Scheduler s, long service) {
            this.s = s;
            this.service = service;
        }

        void submit(LatencyHistogram lat) {
            waiting.addLast(new long[] {s.now()});
            who.addLast(lat);
            if (!busy) {
                next();
            }
        }

        private void next() {
            if (waiting.isEmpty()) {
                busy = false;
                return;
            }
            busy = true;
            long arrived = waiting.pollFirst()[0];
            LatencyHistogram lat = who.pollFirst();
            busyMicros += service;
            s.schedule(service, () -> {
                lat.record(s.now() - arrived);
                next();
            });
        }
    }
}
