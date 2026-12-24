package com.tutorials.changelog.cache;

import com.tutorials.changelog.support.Hashing;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Consistent hashing with 100 virtual nodes per node: a key belongs to the first point clockwise
 * from its hash. App servers and the invalidator must build the same ring, or a delete goes to a
 * node that never had the key. The ring is fixed here; the consistent-hashing lesson covers
 * adding and removing nodes.
 *
 * @author Animesh Kumar Dubey
 */
public final class HashRing {

    private static final int VIRTUAL_NODES = 100;

    private final TreeMap<Long, String> points = new TreeMap<>();

    /**
     * Builds the ring.
     *
     * @param nodes node names, at least one
     */
    public HashRing(List<String> nodes) {
        for (String node : nodes) {
            for (int i = 0; i < VIRTUAL_NODES; i++) {
                points.put(Hashing.position(node + "#" + i), node);
            }
        }
    }

    /**
     * Finds the owner of a key.
     *
     * @param key cache key
     * @return node name
     */
    public String owner(String key) {
        Map.Entry<Long, String> next = points.ceilingEntry(Hashing.position(key));
        return (next == null ? points.firstEntry() : next).getValue();
    }
}
