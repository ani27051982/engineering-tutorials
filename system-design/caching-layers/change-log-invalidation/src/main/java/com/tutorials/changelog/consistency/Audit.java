package com.tutorials.changelog.consistency;

import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.db.Database;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Compares every cached value with the database. It looks at values and not at versions, so it
 * would also catch a mistake in the version rule itself.
 *
 * @author Animesh Kumar Dubey
 */
public final class Audit {

    private Audit() {
    }

    /**
     * Lists the keys whose cached value differs from the database now. Run it when no writes are
     * in flight; otherwise a key that is just being invalidated is reported as well.
     *
     * @param db      the truth
     * @param cluster the cache
     * @param now     entries past their TTL at this time are skipped, nobody can read them
     * @return stale keys, sorted
     */
    public static List<String> staleKeys(Database db, CacheCluster cluster, long now) {
        TreeMap<String, String> stale = new TreeMap<>();
        for (CacheNode node : cluster.nodes()) {
            node.entries().forEach((key, entry) -> {
                if (entry.expiresAt() > now && !Objects.equals(entry.value(), db.peek(key).value())) {
                    stale.put(key, entry.value());
                }
            });
        }
        return new ArrayList<>(stale.keySet());
    }

    /**
     * @param cluster the cache
     * @return entries on all nodes
     */
    public static int cachedKeys(CacheCluster cluster) {
        return cluster.nodes().stream().mapToInt(n -> n.entries().size()).sum();
    }
}
