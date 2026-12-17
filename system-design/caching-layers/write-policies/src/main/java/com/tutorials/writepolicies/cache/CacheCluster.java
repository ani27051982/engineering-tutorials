package com.tutorials.writepolicies.cache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A partitioned cache tier: N {@link CacheNode}s and a {@link HashRing} that maps each key
 * to its owner (and, for a replicated write-back buffer, to a replica: the next distinct
 * node clockwise, which is also the node that takes the key over if the owner leaves).
 *
 * <p>A crashed node stays on the ring until the failure detector removes it, so for a
 * while requests routed to it fail (the detection window). The policy code decides what
 * that means: a miss for readers, an invalidation to retry for writers, a fallback to the
 * database for write-back.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheCluster {

    private final Map<String, CacheNode> nodes = new LinkedHashMap<>();
    private final HashRing ring;

    /**
     * Creates the cluster with every node on the ring.
     *
     * @param ids             node ids
     * @param capacityPerNode entries per node
     * @param vnodes          ring points per node
     */
    public CacheCluster(List<String> ids, int capacityPerNode, int vnodes) {
        this.ring = new HashRing(vnodes);
        for (String id : ids) {
            nodes.put(id, new CacheNode(id, capacityPerNode));
            ring.add(id);
        }
    }

    /**
     * Creates {@code n} nodes named {@code cache-1} to {@code cache-n}.
     *
     * @param n               nodes
     * @param capacityPerNode entries per node
     * @param vnodes          ring points per node
     * @return the cluster
     */
    public static CacheCluster of(int n, int capacityPerNode, int vnodes) {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            ids.add("cache-" + i);
        }
        return new CacheCluster(ids, capacityPerNode, vnodes);
    }

    /** @return the ring */
    public HashRing ring() {
        return ring;
    }

    /** @return every node, on the ring or not */
    public List<CacheNode> nodes() {
        return new ArrayList<>(nodes.values());
    }

    /**
     * @param id node id
     * @return the node
     */
    public CacheNode node(String id) {
        CacheNode n = nodes.get(id);
        if (n == null) {
            throw new java.util.NoSuchElementException("no cache node " + id);
        }
        return n;
    }

    /**
     * The node that owns a key now.
     *
     * @param key item id
     * @return the node
     * @throws CacheUnavailableException if no node is on the ring
     */
    public CacheNode owner(String key) {
        String id = ring.owner(key);
        if (id == null) {
            throw new CacheUnavailableException("no cache node on the ring");
        }
        return nodes.get(id);
    }

    /**
     * The replica of a key: the second distinct node clockwise.
     *
     * @param key item id
     * @return the node, or null with a single-node ring
     */
    public CacheNode replica(String key) {
        List<String> walk = ring.walk(key, 2);
        return walk.size() < 2 ? null : nodes.get(walk.get(1));
    }
}
