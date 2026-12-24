package com.tutorials.changelog.cache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * The cache nodes {@code cache-1} to {@code cache-N} and the ring that places keys on them.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheCluster {

    private final Map<String, CacheNode> nodes = new LinkedHashMap<>();
    private final HashRing ring;

    /**
     * Creates the nodes.
     *
     * @param count  how many, at least 1
     * @param config settings of every node
     */
    public CacheCluster(int count, CacheNode.Config config) {
        for (int i = 1; i <= count; i++) {
            nodes.put("cache-" + i, new CacheNode("cache-" + i, config));
        }
        this.ring = new HashRing(new ArrayList<>(nodes.keySet()));
    }

    /**
     * @param key cache key
     * @return the node that holds it
     */
    public CacheNode owner(String key) {
        return nodes.get(ring.owner(key));
    }

    /**
     * @param id node name
     * @return the node
     * @throws NoSuchElementException if there is none
     */
    public CacheNode node(String id) {
        CacheNode node = nodes.get(id);
        if (node == null) {
            throw new NoSuchElementException("no cache node " + id);
        }
        return node;
    }

    /** @return every node, in name order */
    public List<CacheNode> nodes() {
        return List.copyOf(nodes.values());
    }

    /** @return the counters of all nodes added up */
    public CacheNode.Stats stats() {
        long[] t = new long[7];
        for (CacheNode n : nodes.values()) {
            CacheNode.Stats s = n.stats();
            long[] v = {s.hits(), s.misses(), s.fills(), s.refusedFills(), s.removed(), s.keptNewer(), s.notCached()};
            for (int i = 0; i < t.length; i++) {
                t[i] += v[i];
            }
        }
        return new CacheNode.Stats(t[0], t[1], t[2], t[3], t[4], t[5], t[6]);
    }
}
