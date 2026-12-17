package com.tutorials.writepolicies.cache;

import com.tutorials.writepolicies.support.Hashing;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Consistent hashing with virtual nodes: every cache node owns {@code vnodes} points on a
 * 64-bit ring, and a key belongs to the first point clockwise from its hash.
 *
 * <p>Removing a node moves only the keys it owned (about 1/N of them) to the next points
 * clockwise, which are spread over the surviving nodes; {@code hash mod N} would move
 * about (N-1)/N of all keys. Virtual nodes keep the shares even (with 100 per node the
 * largest share is a few percent above the average).
 *
 * @author Animesh Kumar Dubey
 */
public final class HashRing {

    private final TreeMap<Long, String> points = new TreeMap<>();
    private final Set<String> nodes = new LinkedHashSet<>();
    private final int vnodes;

    /**
     * Creates an empty ring.
     *
     * @param vnodes points per node, at least 1
     */
    public HashRing(int vnodes) {
        if (vnodes < 1) {
            throw new IllegalArgumentException("vnodes must be >= 1");
        }
        this.vnodes = vnodes;
    }

    /**
     * Adds a node's points.
     *
     * @param node node id
     */
    public synchronized void add(String node) {
        if (nodes.add(node)) {
            for (int i = 0; i < vnodes; i++) {
                points.put(Hashing.ringPosition(node + "#" + i), node);
            }
        }
    }

    /**
     * Removes a node's points.
     *
     * @param node node id
     */
    public synchronized void remove(String node) {
        if (nodes.remove(node)) {
            points.values().removeIf(node::equals);
        }
    }

    /** @return the nodes on the ring, in the order they were added */
    public synchronized List<String> nodes() {
        return new ArrayList<>(nodes);
    }

    /**
     * The node that owns a key.
     *
     * @param key item id
     * @return node id, or null when the ring is empty
     */
    public synchronized String owner(String key) {
        List<String> walk = walk(key, 1);
        return walk.isEmpty() ? null : walk.get(0);
    }

    /**
     * The first {@code n} distinct nodes clockwise from a key: the owner, then its
     * replicas. When the owner is removed, the second node becomes the owner, which is
     * why a write-back replica is kept there.
     *
     * @param key item id
     * @param n   how many distinct nodes
     * @return up to n node ids
     */
    public synchronized List<String> walk(String key, int n) {
        List<String> out = new ArrayList<>();
        if (points.isEmpty()) {
            return out;
        }
        long h = Hashing.ringPosition(key);
        SortedMap<Long, String> tail = points.tailMap(h);
        for (Map<Long, String> part : List.<Map<Long, String>>of(tail, points.headMap(h))) {
            for (String node : part.values()) {
                if (!out.contains(node)) {
                    out.add(node);
                    if (out.size() == n) {
                        return out;
                    }
                }
            }
        }
        return out;
    }
}
