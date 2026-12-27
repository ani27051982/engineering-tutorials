// Author: Animesh Kumar Dubey
package com.tutorials.tickets.routing;

import com.tutorials.tickets.core.Hashing;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Decides which hold node owns a show's seats.
 *
 * <ul>
 *   <li>A show's inventory unit is the show itself ({@code shw-mum-7}), or, for a hot show
 *       split by section, one slice of its rows ({@code shw-concert#2}). A hold never spans
 *       two units, so one node is the single writer of every seat in a unit.</li>
 *   <li>Units hash to one of {@code P} partitions ({@code hash(unit) mod P}); partitions are
 *       spread over the general pool of nodes by bounded-load rendezvous hashing, so adding
 *       or removing a node moves about {@code P / N} partitions, plus a few between the
 *       other nodes, and no node gets more than {@code ceil(P / N)}.</li>
 *   <li>A hot show is pinned: its units go round robin to dedicated nodes that serve
 *       nothing else, so an on-sale cannot slow down the other shows (hot show
 *       isolation).</li>
 * </ul>
 * Bookings, payments and the catalogue are sharded by city instead (a city's data lives in
 * its region), see {@link #bookingShard}.
 *
 * <p>Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShowRouter {

    private record Pin(int shards, List<String> nodes) {
    }

    private final int partitions;
    private final List<String> pool = new ArrayList<>();
    private final Map<String, Pin> pins = new TreeMap<>();
    private String[] owner;

    /**
     * @param partitions number of partitions (fixed for the life of the cluster)
     * @param nodes      the general pool of hold nodes
     */
    public ShowRouter(int partitions, List<String> nodes) {
        if (partitions < 1 || nodes.isEmpty()) {
            throw new IllegalArgumentException("need at least one partition and one node");
        }
        this.partitions = partitions;
        pool.addAll(nodes);
        owner = Hashing.assign(partitions, pool);
    }

    /** @return the number of partitions */
    public int partitions() {
        return partitions;
    }

    /**
     * Pins a hot show to dedicated nodes and optionally splits it by rows.
     *
     * @param showId the show
     * @param shards how many slices of rows (1 keeps it whole)
     * @param nodes  dedicated nodes (removed from the general pool)
     * @return partitions that moved because the pool shrank
     */
    public synchronized int pin(String showId, int shards, List<String> nodes) {
        if (shards < 1 || nodes.isEmpty()) {
            throw new IllegalArgumentException("need at least one shard and one node");
        }
        pins.put(showId, new Pin(shards, List.copyOf(nodes)));
        int moved = 0;
        for (String n : nodes) {
            if (pool.remove(n)) {
                moved += reassign();
            }
        }
        return moved;
    }

    /**
     * @param showId show
     * @return number of units the show is split into (1 when not split)
     */
    public synchronized int shards(String showId) {
        Pin p = pins.get(showId);
        return p == null ? 1 : p.shards;
    }

    /**
     * @param showId show
     * @return true if the show is pinned to dedicated nodes
     */
    public synchronized boolean pinned(String showId) {
        return pins.containsKey(showId);
    }

    /**
     * @param showId show
     * @param row    the seat's row index
     * @param rows   rows in the screen
     * @return the inventory unit that owns the seat
     */
    public synchronized String unitKey(String showId, int row, int rows) {
        Pin p = pins.get(showId);
        if (p == null || p.shards == 1) {
            return showId;
        }
        return showId + "#" + (row * p.shards / rows);
    }

    /**
     * @param unitKey a unit
     * @return its partition
     */
    public int partition(String unitKey) {
        return Hashing.partition(unitKey, partitions);
    }

    /**
     * @param unitKey a unit
     * @return the node that owns it
     */
    public synchronized String nodeFor(String unitKey) {
        int hash = unitKey.indexOf('#');
        String showId = hash < 0 ? unitKey : unitKey.substring(0, hash);
        Pin p = pins.get(showId);
        if (p != null) {
            int shard = hash < 0 ? 0 : Integer.parseInt(unitKey.substring(hash + 1));
            return p.nodes.get(shard % p.nodes.size());
        }
        return owner[partition(unitKey)];
    }

    /**
     * Adds a node to the general pool.
     *
     * @param node node id
     * @return partitions that moved: its own share, and a few between the other nodes to
     *         keep every node under the bound
     */
    public synchronized int addNode(String node) {
        if (pool.contains(node)) {
            return 0;
        }
        pool.add(node);
        return reassign();
    }

    /**
     * Removes a node from the general pool (decommission or permanent failure).
     *
     * @param node node id
     * @return partitions that moved off it
     */
    public synchronized int removeNode(String node) {
        if (!pool.remove(node)) {
            return 0;
        }
        return reassign();
    }

    private int reassign() {
        String[] next = Hashing.assign(partitions, pool);
        int moved = 0;
        for (int i = 0; i < partitions; i++) {
            if (owner[i] == null || !owner[i].equals(next[i])) {
                moved++;
            }
        }
        owner = next;
        return moved;
    }

    /** @return node id to the number of general partitions it owns, by node id */
    public synchronized Map<String, Integer> partitionsPerNode() {
        Map<String, Integer> out = new TreeMap<>();
        for (String n : pool) {
            out.put(n, 0);
        }
        for (String o : owner) {
            out.merge(o, 1, Integer::sum);
        }
        return out;
    }

    /** @return the general pool, in insertion order */
    public synchronized List<String> pool() {
        return List.copyOf(pool);
    }

    /** @return every node, pinned ones included */
    public synchronized List<String> allNodes() {
        List<String> out = new ArrayList<>(pool);
        for (Pin p : pins.values()) {
            for (String n : p.nodes) {
                if (!out.contains(n)) {
                    out.add(n);
                }
            }
        }
        return out;
    }

    /**
     * The bookings shard of a city: bookings, payments and tickets of a city live in its
     * region's database, close to its users, and a city never spans two shards.
     *
     * @param region the city's region (from the catalogue)
     * @return the shard name
     */
    public static String bookingShard(String region) {
        return "bookings-" + region;
    }

    /** @return pinned shows as show id to "N shards on [nodes]" */
    public synchronized Map<String, String> describePins() {
        Map<String, String> out = new LinkedHashMap<>();
        this.pins.forEach((k, v) -> out.put(k, v.shards + " shards on " + v.nodes));
        return out;
    }
}
