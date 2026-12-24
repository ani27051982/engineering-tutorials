package com.tutorials.changelog.examples;

import com.tutorials.changelog.app.AppServer;
import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.consistency.Audit;
import com.tutorials.changelog.consistency.StalenessTracker;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.invalidation.CheckpointStore;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.SimulatedCrash;
import com.tutorials.changelog.support.VirtualClock;
import java.util.List;

/**
 * A complete small system on a virtual clock: database, cache cluster, app server and
 * invalidator. The worked examples and many tests are written on top of it.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    /** The clock everything here uses. */
    public final VirtualClock clock = new VirtualClock();
    /** The database, with two log partitions unless told otherwise. */
    public final Database db;
    /** The cache nodes. */
    public final CacheCluster cluster;
    /** Survives a crash of the invalidator. */
    public final CheckpointStore store = new CheckpointStore();
    /** Measures staleness. */
    public final StalenessTracker tracker = new StalenessTracker(1_000);
    /** The app server; its round trips move the clock by fixed times. */
    public final AppServer app;
    private final Invalidator.Config config;
    /** The running invalidator, or null while it is stopped. */
    public Invalidator invalidator;

    /**
     * Builds the system and starts the invalidator.
     *
     * @param nodes      cache nodes
     * @param partitions log partitions
     * @param node       settings of the cache nodes
     * @param config     settings of the invalidator
     */
    public World(int nodes, int partitions, CacheNode.Config node, Invalidator.Config config) {
        this.db = new Database(partitions, clock);
        this.cluster = new CacheCluster(nodes, node);
        this.app = new AppServer(db, cluster, clock, clock::advance, Latency.fixed(), 1,
                tracker::committed);
        this.config = config;
        startInvalidator(CrashPlan.none());
    }

    /** @return invalidator settings that act at once: no batching delay, position saved every round */
    public static Invalidator.Config immediate() {
        return Invalidator.Config.standard().batching(3, 0).saving(0, Invalidator.SavePoint.AFTER_ACK);
    }

    /**
     * Replaces the invalidator with a new one that starts from the saved position.
     *
     * @param crash where the new one dies
     */
    public void startInvalidator(CrashPlan crash) {
        invalidator = new Invalidator(db, cluster, store, config, crash);
    }

    /**
     * Fills the table and the cache: items {@code p1..pN}, spread over the given categories, every
     * key read once. The invalidator has settled the inserts and saved its position.
     *
     * @param items      how many
     * @param categories category names, used in turn
     */
    public void warm(int items, String... categories) {
        for (int i = 1; i <= items; i++) {
            put("p" + i, categories[(i - 1) % categories.length], "v1");
        }
        settle();
        readAll();
        settle();
    }

    /**
     * Commits a row directly, with no app server and no cache delete.
     *
     * @param id       item id
     * @param category category or null to keep it
     * @param value    data
     * @return the change
     */
    public Change put(String id, String category, String value) {
        Change change = db.put(id, category, value);
        tracker.committed(change);
        return change;
    }

    /** Reads every key there is once, through the cache. */
    public void readAll() {
        db.keys().forEach(app::read);
    }

    /** Runs the invalidator until nothing is waiting. */
    public void settle() {
        invalidator.pump(clock.micros());
        while (invalidator.lag(clock.micros()).records() > 0) {
            clock.advance(1_000);
            invalidator.pump(clock.micros());
        }
    }

    /**
     * Runs the invalidator until it is done or dies.
     *
     * @return true if it died
     */
    public boolean settleOrCrash() {
        try {
            settle();
            return false;
        } catch (SimulatedCrash crash) {
            return true;
        }
    }

    /** @return keys whose cached value is not the database's */
    public List<String> staleKeys() {
        return Audit.staleKeys(db, cluster, clock.micros());
    }

    /**
     * @param id item id
     * @return the node that holds the item's key
     */
    public CacheNode ownerOfItem(String id) {
        return cluster.owner(CacheKeys.item(id));
    }
}
