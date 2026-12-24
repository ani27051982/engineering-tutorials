package com.tutorials.changelog.app;

import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.CacheUnavailableException;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.db.Snapshot;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.TimeSource;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The application side of cache-aside: reads look in the cache first and fill it on a miss;
 * writes commit to the database and may then delete the cache keys themselves.
 *
 * @author Animesh Kumar Dubey
 */
public final class AppServer {

    /** Where a read was answered. */
    public enum Source {
        /** A cache entry. */
        CACHE,
        /** The database, after a miss. */
        DATABASE,
        /** The database, because the cache node did not serve. */
        DATABASE_NODE_AWAY
    }

    /**
     * An answered read.
     *
     * @param value   the value, null if there is none
     * @param version commit version the value was read at
     * @param source  where it came from
     */
    public record Answer(String value, long version, Source source) {
    }

    private final Database db;
    private final CacheCluster cluster;
    private final TimeSource clock;
    private final Pause pause;
    private final Latency latency;
    private final Random random;
    private final Consumer<Change> witness;
    private final AtomicLong deletesSent = new AtomicLong();
    private final AtomicLong deletesFailed = new AtomicLong();
    private final AtomicLong fillsFailed = new AtomicLong();

    /**
     * Creates an app server.
     *
     * @param db      the database
     * @param cluster the cache
     * @param clock   the time
     * @param pause   how to wait for a round trip
     * @param latency how long round trips take
     * @param seed    seed of the latency spread
     * @param witness told about every commit at once, even if this server dies next (for measuring)
     */
    public AppServer(Database db, CacheCluster cluster, TimeSource clock, Pause pause, Latency latency, long seed,
                     Consumer<Change> witness) {
        this.db = db;
        this.cluster = cluster;
        this.clock = clock;
        this.pause = pause;
        this.latency = latency;
        this.random = new Random(seed);
        this.witness = witness;
    }

    /**
     * Reads a key through the cache.
     *
     * @param key an item or category key
     * @return the value and where it came from
     */
    public Answer read(String key) {
        CacheNode node = cluster.owner(key);
        pause.micros(latency.cacheMicros());
        Source source = Source.DATABASE;
        try {
            CacheNode.Entry hit = node.get(key, clock.micros());
            if (hit != null) {
                return new Answer(hit.value(), hit.version(), Source.CACHE);
            }
        } catch (CacheUnavailableException away) {
            source = Source.DATABASE_NODE_AWAY;
        }
        Snapshot row = load(key);
        if (row.value() != null && source == Source.DATABASE) {
            fill(node, key, row);
        }
        return new Answer(row.value(), row.version(), source);
    }

    /** The answer travels back for a while after the row was read. Old fills are born here. */
    private Snapshot load(String key) {
        long time = latency.sample(latency.readMicros(), random);
        pause.micros(time / 2);
        Snapshot row = db.read(key);
        pause.micros(time - time / 2);
        return row;
    }

    private void fill(CacheNode node, String key, Snapshot row) {
        pause.micros(latency.cacheMicros());
        try {
            node.fill(key, row.value(), row.version(), clock.micros());
        } catch (CacheUnavailableException away) {
            // The node went away after the miss. The reader has its value, so nothing is lost.
            fillsFailed.incrementAndGet();
        }
    }

    /**
     * Inserts or changes an item.
     *
     * @param id         item id
     * @param category   its category, or null to keep the current one
     * @param value      its data
     * @param deleteKeys true: delete the cache keys after the commit; false: leave it to the log
     * @param crash      where this app server dies
     * @return the committed change
     */
    public Change write(String id, String category, String value, boolean deleteKeys, CrashPlan crash) {
        return commit(() -> db.put(id, category, value), deleteKeys, crash).orElseThrow();
    }

    /**
     * Deletes an item.
     *
     * @param id         item id
     * @param deleteKeys as in {@link #write}
     * @return the committed change, or empty if there was no such item
     */
    public Optional<Change> remove(String id, boolean deleteKeys) {
        return commit(() -> db.delete(id), deleteKeys, CrashPlan.none());
    }

    private Optional<Change> commit(Supplier<Change> statement, boolean deleteKeys, CrashPlan crash) {
        crash.reached(WriteStep.REQUEST_RECEIVED);
        long time = latency.sample(latency.writeMicros(), random);
        pause.micros(time / 2);
        Optional<Change> change = Optional.ofNullable(statement.get());
        change.ifPresent(witness);
        pause.micros(time - time / 2);
        crash.reached(WriteStep.COMMITTED);
        for (String key : deleteKeys ? change.map(CacheKeys::of).orElse(Set.of()) : Set.<String>of()) {
            pause.micros(latency.cacheMicros());
            deleteOne(new Delete(key, change.orElseThrow().version()));
            crash.reached(WriteStep.KEY_DELETED);
        }
        crash.reached(WriteStep.BEFORE_ANSWER);
        return change;
    }

    private void deleteOne(Delete delete) {
        deletesSent.incrementAndGet();
        try {
            cluster.owner(delete.key()).delete(delete, clock.micros());
        } catch (CacheUnavailableException away) {
            deletesFailed.incrementAndGet();
        }
    }

    /** @return cache deletes this app server sent, one packet each */
    public long deletesSent() {
        return deletesSent.get();
    }

    /** @return fills that found the node away */
    public long fillsFailed() {
        return fillsFailed.get();
    }

    /** @return how many of the deletes found the node away */
    public long deletesFailed() {
        return deletesFailed.get();
    }
}
