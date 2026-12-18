// Author: Animesh Kumar Dubey
package com.tutorials.pool.routing;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Hashing;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Routes statements to shards, and inside a shard to its primary or its replica, with one
 * pool per shard and per role.
 *
 * <p><b>Partitioning.</b> A key (user id) hashes to one of {@code slots} slots and a slot
 * table maps slots to shards, so moving a slot ({@link #moveSlot}) rebalances without
 * rehashing every key. Each shard has its own primary pool and replica pool: one slow or
 * hot shard cannot take connections from the others, and each pool can be sized for its
 * own traffic ({@link #resizeByLittlesLaw}). The price: every application instance holds
 * {@code shards * 2 * poolSize} connections.
 *
 * <p><b>Consistency.</b> Writes go to the primary. Reads go to the replica, which applies
 * writes after a lag, so a user who just wrote can read old data. {@link ReadMode#REPLICA}
 * shows that anomaly; {@link ReadMode#READ_YOUR_WRITES} remembers the log sequence number
 * (LSN) of each user's last write and reads from the replica only once the replica has
 * applied it, otherwise from the primary. (A real service carries that LSN in the user's
 * session or a cookie; here the router keeps it per user id.)
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardRouter {

    /** Where reads go. */
    public enum ReadMode {
        /** Always the primary: consistent, and the replicas do nothing. */
        PRIMARY,
        /** Always the replica: scales reads, and can return data older than your own write. */
        REPLICA,
        /** The replica if it has applied the user's last write, otherwise the primary. */
        READ_YOUR_WRITES
    }

    /** One shard: a primary, a replica and a pool for each. */
    public static final class Shard {
        final int id;
        final DatabaseServer primary;
        final DatabaseServer replica;
        final QueryRunner writer;
        final QueryRunner reader;
        long writes;
        long reads;
        long usageMark;

        Shard(int id, DatabaseServer primary, DatabaseServer replica, QueryRunner writer, QueryRunner reader) {
            this.id = id;
            this.primary = primary;
            this.replica = replica;
            this.writer = writer;
            this.reader = reader;
        }

        /** @return the shard number */
        public int id() {
            return id;
        }

        /** @return the primary pool */
        public ConnectionPool primaryPool() {
            return writer.pool();
        }

        /** @return the replica pool */
        public ConnectionPool replicaPool() {
            return reader.pool();
        }

        /** @return the primary */
        public DatabaseServer primary() {
            return primary;
        }

        /** @return the replica */
        public DatabaseServer replica() {
            return replica;
        }

        /** @return statements routed to this shard */
        public long requests() {
            return writes + reads;
        }
    }

    /**
     * A routed read.
     *
     * @param outcome  what the runner returned
     * @param shard    shard number
     * @param role     {@code primary} or {@code replica}
     * @param stale    true if the answer is older than the user's own last write
     */
    public record Read(Outcome outcome, int shard, String role, boolean stale) {
    }

    private final int[] slotToShard;
    private final List<Shard> shards = new ArrayList<>();
    private final Map<String, Long> lastWriteLsn = new HashMap<>();
    private ReadMode mode;
    private long replicaReads;
    private long primaryReads;
    private long primaryFallbacks;
    private long staleReads;
    private long movedKeys;

    /**
     * @param slots number of hash slots (fixed; more slots than shards)
     * @param mode  read routing
     */
    public ShardRouter(int slots, ReadMode mode) {
        this.slotToShard = new int[slots];
        this.mode = mode;
    }

    /**
     * Adds a shard with its own primary and replica pools (no slots yet; call
     * {@link #assignEvenly()} or {@link #moveSlot}).
     *
     * @param primary     primary server
     * @param replica     replica server
     * @param primaryPool primary pool settings
     * @param replicaPool replica pool settings
     * @param options     application settings
     * @param log         pool log sink
     * @return the shard
     */
    public Shard addShard(DatabaseServer primary, DatabaseServer replica, PoolConfig primaryPool,
                          PoolConfig replicaPool, QueryRunner.Options options, Consumer<String> log) {
        int id = shards.size();
        PoolConfig pp = primaryPool.copy();
        pp.name = "s" + id + "-primary";
        PoolConfig rp = replicaPool.copy();
        rp.name = "s" + id + "-replica";
        ConnectionPool p = new ConnectionPool(primary, pp, log).start();
        ConnectionPool r = new ConnectionPool(replica, rp, log).start();
        Shard sh = new Shard(id, primary, replica, new QueryRunner(primary, p, options),
                new QueryRunner(replica, r, options));
        shards.add(sh);
        return sh;
    }

    /** Spreads the slots round-robin over the shards. */
    public void assignEvenly() {
        for (int i = 0; i < slotToShard.length; i++) {
            slotToShard[i] = i % shards.size();
        }
    }

    /** @return the shards */
    public List<Shard> shards() {
        return shards;
    }

    /**
     * @param key a user id
     * @return the shard that owns it
     */
    public Shard shardFor(String key) {
        return shards.get(slotToShard[Hashing.slot(key, slotToShard.length)]);
    }

    /**
     * @param mode new read routing
     */
    public void mode(ReadMode mode) {
        this.mode = mode;
    }

    /**
     * Writes a row on the key's primary and remembers the write's LSN for the user.
     *
     * @param key       user id
     * @param value     row
     * @param requestId request id
     * @param origin    call site
     * @param done      receives the outcome; its result value is the LSN
     */
    public void write(String key, String value, String requestId, String origin, Consumer<Outcome> done) {
        Shard sh = shardFor(key);
        sh.writes++;
        sh.writer.run(requestId, origin, Query.write(key, value), o -> {
            if (o.ok()) {
                lastWriteLsn.merge(key, o.result().lsn(), Math::max);
            }
            done.accept(o);
        });
    }

    /**
     * Reads a key's rows, routed by the read mode.
     *
     * @param key       user id
     * @param requestId request id
     * @param origin    call site
     * @param done      receives the routed read
     */
    public void read(String key, String requestId, String origin, Consumer<Read> done) {
        read(key, mode, requestId, origin, done);
    }

    /**
     * Reads a key's rows with an explicit read mode for this one call.
     *
     * @param key       user id
     * @param mode      routing for this read
     * @param requestId request id
     * @param origin    call site
     * @param done      receives the routed read
     */
    public void read(String key, ReadMode mode, String requestId, String origin, Consumer<Read> done) {
        Shard sh = shardFor(key);
        sh.reads++;
        long need = lastWriteLsn.getOrDefault(key, 0L);
        boolean replica = switch (mode) {
            case PRIMARY -> false;
            case REPLICA -> true;
            case READ_YOUR_WRITES -> sh.replica.appliedLsn() >= need;
        };
        if (!replica && mode == ReadMode.READ_YOUR_WRITES) {
            primaryFallbacks++;
        }
        if (replica) {
            replicaReads++;
        } else {
            primaryReads++;
        }
        QueryRunner runner = replica ? sh.reader : sh.writer;
        runner.run(requestId, origin, Query.read(key), o -> {
            boolean stale = o.ok() && replica && o.result().lsn() < need;
            if (stale) {
                staleReads++;
            }
            done.accept(new Read(o, sh.id, replica ? "replica" : "primary", stale));
        });
    }

    /**
     * Moves one slot to another shard: copies the slot's rows to the target primary and
     * replica (a bulk copy; writes to the slot are assumed paused meanwhile) and flips the
     * slot table. Pools need no change: each shard already has its own.
     *
     * @param slot    slot number
     * @param toShard target shard
     * @return keys moved
     */
    public int moveSlot(int slot, int toShard) {
        Shard from = shards.get(slotToShard[slot]);
        Shard to = shards.get(toShard);
        if (from == to) {
            return 0;
        }
        int moved = 0;
        for (Map.Entry<String, List<String>> e : new ArrayList<>(from.primary.allRows().entrySet())) {
            if (Hashing.slot(e.getKey(), slotToShard.length) == slot) {
                to.primary.load(e.getKey(), e.getValue());
                to.replica.load(e.getKey(), e.getValue());
                lastWriteLsn.remove(e.getKey()); // LSNs are per shard; the copy is on both servers
                moved++;
            }
        }
        slotToShard[slot] = toShard;
        movedKeys += moved;
        return moved;
    }

    /**
     * Re-sizes the primary pools from a connection budget, by Little's law: each pool gets a
     * share of the budget proportional to the connection time its borrowers used since the
     * last call (busy connections = throughput * hold time), at least 2.
     *
     * @param budget connections to divide among the primary pools
     * @return new size per shard
     */
    public Map<Integer, Integer> resizeByLittlesLaw(int budget) {
        long[] used = new long[shards.size()];
        long total = 0;
        for (Shard sh : shards) {
            long sum = sh.primaryPool().usage().sumMicros();
            used[sh.id] = sum - sh.usageMark;
            sh.usageMark = sum;
            total += used[sh.id];
        }
        Map<Integer, Integer> sizes = new LinkedHashMap<>();
        for (Shard sh : shards) {
            int size = total == 0 ? budget / shards.size()
                    : (int) Math.max(2, Math.round((double) budget * used[sh.id] / total));
            sh.primaryPool().resize(size);
            sizes.put(sh.id, size);
        }
        return sizes;
    }

    /** @return number of slots per shard */
    public int[] slotsPerShard() {
        int[] n = new int[shards.size()];
        for (int s : slotToShard) {
            n[s]++;
        }
        return n;
    }

    /** @return reads served by replicas */
    public long replicaReads() {
        return replicaReads;
    }

    /** @return reads served by primaries */
    public long primaryReads() {
        return primaryReads;
    }

    /** @return reads sent to the primary because the replica had not caught up */
    public long primaryFallbacks() {
        return primaryFallbacks;
    }

    /** @return reads that returned data older than the user's own last write */
    public long staleReads() {
        return staleReads;
    }

    /** @return keys moved by rebalancing */
    public long movedKeys() {
        return movedKeys;
    }

    /** @return the read mode */
    public ReadMode mode() {
        return mode;
    }
}
