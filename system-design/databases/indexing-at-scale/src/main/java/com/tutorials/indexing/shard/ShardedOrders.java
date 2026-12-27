package com.tutorials.indexing.shard;

import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.support.Backoff;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Orders sharded by id over N shards, with a secondary index on {@code userId} kept two ways at
 * once, so the two can be compared on the same data.
 *
 * <ul>
 *   <li><b>Local index</b> (document-partitioned): each shard indexes its own rows. A write
 *       touches one shard; a query by user must ask every shard (scatter-gather), so its latency
 *       is the slowest shard's and its load is N requests.</li>
 *   <li><b>Global index</b> (term-partitioned): the index itself is sharded by {@code userId}. A
 *       query asks one index shard and then fetches the rows from their shards; a write touches the
 *       row's shard and the index shard of the user (a cross-shard write).
 *       <ul>
 *         <li>{@code SYNC}: both are written before the acknowledgement (a distributed
 *             transaction): the index is always current (read-your-writes), the write is slower and
 *             fails when either shard is down.</li>
 *         <li>{@code ASYNC} (DynamoDB global secondary indexes, many search indexes): the row
 *             shard writes the row and an outbox message; the index shard applies it later. The
 *             index is eventually consistent: a query right after a write can miss the new row
 *             (a stale index read). Messages may be delayed, duplicated, reordered or refused by a
 *             down shard; they are retried with jittered back-off and applied idempotently by row
 *             version (last writer wins per index key, with tombstones for deletes), and a query
 *             re-checks every row it fetches against the base row.</li>
 *       </ul>
 *   </li>
 * </ul>
 * Time is passed in explicitly (microseconds), so tests and the simulation are deterministic.
 * Not thread-safe; the HTTP service serialises calls.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardedOrders {

    /** How the global index is maintained. */
    public enum GlobalMode {
        /** In the same distributed transaction as the row. */
        SYNC,
        /** By an asynchronous message after the row is committed. */
        ASYNC
    }

    /**
     * One order.
     *
     * @param id      primary key (decides the row's shard)
     * @param userId  the indexed column (decides the global index shard)
     * @param amount  cents
     * @param version incremented by every change of the row
     */
    public record Order(long id, long userId, long amount, long version) {
    }

    /**
     * Settings.
     *
     * @param shards        number of shards
     * @param slots         hash slots
     * @param mode          global index maintenance
     * @param lagMicros     minimum delay of an async index message
     * @param jitterMicros  extra random delay (0 to this), which also reorders messages
     * @param duplicateRate share of messages delivered twice
     * @param versioned     apply each half of a message only if it is newer than the last change of that
     *                      index key, deletes included (off: the bug)
     * @param recheck       a global-index query re-checks each fetched row (off: the bug)
     * @param backoff       retry delays for a message an index shard refused
     * @param seed          random seed
     */
    public record Config(int shards, int slots, GlobalMode mode, long lagMicros, long jitterMicros,
                         double duplicateRate, boolean versioned, boolean recheck, Backoff backoff, long seed) {

        /**
         * 16 shards, 256 slots, async with 2 to 12 ms lag, versioned, re-checked.
         *
         * @param mode the global index mode
         * @return the config
         */
        public static Config defaults(GlobalMode mode) {
            return new Config(16, 256, mode, 2_000, 10_000, 0.0, true, true, new Backoff(5_000, 200_000), 42);
        }

        /**
         * A copy with other message faults.
         *
         * @param lag       minimum delay
         * @param jitter    extra random delay
         * @param duplicate share delivered twice
         * @return the copy
         */
        public Config withMessages(long lag, long jitter, double duplicate) {
            return new Config(shards, slots, mode, lag, jitter, duplicate, versioned, recheck, backoff, seed);
        }

        /**
         * A copy with the version guard and the re-check on or off.
         *
         * @param versionGuard apply only newer versions
         * @param recheckRows  re-check fetched rows
         * @return the copy
         */
        public Config withSafety(boolean versionGuard, boolean recheckRows) {
            return new Config(shards, slots, mode, lagMicros, jitterMicros, duplicateRate, versionGuard, recheckRows,
                    backoff, seed);
        }
    }

    /**
     * Outcome of a write.
     *
     * @param id         the row id (0 if the write failed before one was assigned)
     * @param ok         whether it was acknowledged
     * @param error      why not
     * @param shards     shards written before the acknowledgement
     * @param crossShard whether more than one shard was written synchronously
     */
    public record WriteResult(long id, boolean ok, String error, List<Integer> shards, boolean crossShard) {
    }

    /**
     * Outcome of a query by user.
     *
     * @param rows            matching rows, by id
     * @param shardsTouched   shards asked
     * @param partial         some shard did not answer, so rows are missing
     * @param error           set when the query failed
     * @param indexEntries    index entries read
     * @param recheckDropped  entries dropped because the fetched row no longer matched
     */
    public record QueryResult(List<Order> rows, List<Integer> shardsTouched, boolean partial, String error,
                              int indexEntries, int recheckDropped) {
    }

    /**
     * What growing the cluster moved.
     *
     * @param slotsMoved         slots handed to the new shards
     * @param rowsMoved          rows copied to another shard (their local index entries with them)
     * @param globalEntriesMoved global index entries moved
     * @param rows               rows in total
     * @param modNWouldMove      rows that {@code hash mod N} would have moved for the same change
     */
    public record GrowResult(int slotsMoved, long rowsMoved, long globalEntriesMoved, long rows, long modNWouldMove) {
    }

    private record Msg(long deliverAt, long seq, long rowId, long oldUser, long newUser, long amount, long version,
                       int attempt, long enqueuedAt) {
    }

    private static final long NONE = Long.MIN_VALUE;

    static final class Shard {
        final Map<Long, Order> rows = new HashMap<>();
        final TreeMap<Key, Long> local = new TreeMap<>();
        final TreeMap<Key, long[]> global = new TreeMap<>();
        /** Latest version applied per global index key, deletes included (tombstones). */
        final Map<Key, Long> versions = new HashMap<>();
        boolean down;
        long requests;
    }

    private final Config config;
    private final ShardMap map;
    private final List<Shard> shards = new ArrayList<>();
    private final PriorityQueue<Msg> outbox = new PriorityQueue<>(
            (a, b) -> a.deliverAt != b.deliverAt ? Long.compare(a.deliverAt, b.deliverAt) : Long.compare(a.seq, b.seq));
    private final SplittableRandom rng;
    private long nextId = 1;
    private long msgSeq;
    private long crossShardWrites;
    private long retries;
    private long duplicates;
    private long appliedMessages;
    private long staleIgnored;
    private long maxLagMicros;
    private long lagSamples;
    private long lagTotal;

    /**
     * Creates an empty cluster.
     *
     * @param config settings
     */
    public ShardedOrders(Config config) {
        this.config = config;
        this.map = new ShardMap(config.shards(), config.slots());
        this.rng = new SplittableRandom(config.seed());
        for (int i = 0; i < config.shards(); i++) {
            shards.add(new Shard());
        }
    }

    /** @return the settings */
    public Config config() {
        return config;
    }

    /** @return the slot map */
    public ShardMap map() {
        return map;
    }

    /** @return number of shards */
    public int shardCount() {
        return shards.size();
    }

    /**
     * Takes a shard down or brings it back.
     *
     * @param shard the shard
     * @param down  true to make it refuse every request
     */
    public void setDown(int shard, boolean down) {
        shards.get(shard).down = down;
    }

    private Shard touch(int s, List<Integer> touched) {
        Shard sh = shards.get(s);
        sh.requests++;
        if (!touched.contains(s)) {
            touched.add(s);
        }
        return sh;
    }

    // ------------------------------------------------------------------ writes

    /**
     * Inserts an order.
     *
     * @param userId the user
     * @param amount cents
     * @param now    current time, microseconds
     * @return the outcome
     */
    public WriteResult insert(long userId, long amount, long now) {
        long id = nextId;
        Order row = new Order(id, userId, amount, 1);
        nextId++; // a refused insert still uses up its id (sequences have gaps)
        return write(row, NONE, now);
    }

    /**
     * Moves an order to another user (an update of the indexed column: the global index must
     * delete the old entry on one index shard and insert the new one on another).
     *
     * @param id      the order
     * @param newUser the new user
     * @param now     current time
     * @return the outcome
     */
    public WriteResult updateUser(long id, long newUser, long now) {
        Shard home = shards.get(map.shardOf(id));
        Order old = home.rows.get(id);
        if (old == null) {
            return new WriteResult(id, false, "no order " + id, List.of(), false);
        }
        return write(new Order(id, newUser, old.amount(), old.version() + 1), old.userId(), now);
    }

    private WriteResult write(Order row, long oldUser, long now) {
        List<Integer> touched = new ArrayList<>();
        int home = map.shardOf(row.id());
        Shard hs = touch(home, touched);
        if (hs.down) {
            return new WriteResult(row.id(), false, "shard " + home + " is down", touched, false);
        }
        if (config.mode() == GlobalMode.SYNC) {
            // Prepare on every index shard involved first: if one is down nothing is written.
            List<Integer> indexShards = new ArrayList<>();
            indexShards.add(map.shardOf(row.userId()));
            if (oldUser != NONE) {
                indexShards.add(map.shardOf(oldUser));
            }
            for (int s : indexShards) {
                Shard is = touch(s, touched);
                if (is.down) {
                    return new WriteResult(row.id(), false, "index shard " + s + " is down; nothing written",
                            touched, touched.size() > 1);
                }
            }
        }
        Order old = hs.rows.put(row.id(), row);
        if (old != null) {
            hs.local.remove(Key.of(old.userId(), old.id()));
        }
        hs.local.put(Key.of(row.userId(), row.id()), row.id());
        if (config.mode() == GlobalMode.SYNC) {
            apply(new Msg(now, ++msgSeq, row.id(), oldUser, row.userId(), row.amount(), row.version(), 0, now), now);
            if (touched.size() > 1) {
                crossShardWrites++;
            }
        } else {
            enqueue(row.id(), oldUser, row.userId(), row.amount(), row.version(), now);
        }
        return new WriteResult(row.id(), true, null, touched, touched.size() > 1);
    }

    private void enqueue(long rowId, long oldUser, long newUser, long amount, long version, long now) {
        long delay = config.lagMicros() + (config.jitterMicros() > 0 ? rng.nextLong(config.jitterMicros() + 1) : 0);
        outbox.add(new Msg(now + delay, ++msgSeq, rowId, oldUser, newUser, amount, version, 0, now));
        if (config.duplicateRate() > 0 && rng.nextDouble() < config.duplicateRate()) {
            long again = delay + (config.jitterMicros() > 0 ? rng.nextLong(config.jitterMicros() + 1) : 0);
            outbox.add(new Msg(now + again, ++msgSeq, rowId, oldUser, newUser, amount, version, 0, now));
            duplicates++;
        }
    }

    /**
     * Delivers every async index message due by {@code now}. A message for a down index shard
     * is retried later with jittered back-off (at-least-once delivery).
     *
     * @param now current time
     * @return messages applied
     */
    public int deliver(long now) {
        int n = 0;
        while (!outbox.isEmpty() && outbox.peek().deliverAt() <= now) {
            Msg m = outbox.poll();
            if (!apply(m, m.deliverAt())) {
                long wait = config.backoff().delayMicros(m.attempt(), rng);
                outbox.add(new Msg(m.deliverAt() + wait, ++msgSeq, m.rowId(), m.oldUser(), m.newUser(), m.amount(),
                        m.version(), m.attempt() + 1, m.enqueuedAt()));
                retries++;
                continue;
            }
            long lag = m.deliverAt() - m.enqueuedAt();
            maxLagMicros = Math.max(maxLagMicros, lag);
            lagTotal += lag;
            lagSamples++;
            n++;
        }
        return n;
    }

    /** Applies one index change on the index shards; false if one of them is down (nothing applied). */
    private boolean apply(Msg m, long now) {
        int newShard = map.shardOf(m.newUser());
        int oldShard = m.oldUser() == NONE ? -1 : map.shardOf(m.oldUser());
        if (shards.get(newShard).down || (oldShard >= 0 && shards.get(oldShard).down)) {
            return false;
        }
        if (oldShard >= 0 && m.oldUser() != m.newUser()) {
            Shard s = shards.get(oldShard);
            Key k = Key.of(m.oldUser(), m.rowId());
            if (!config.versioned() || s.versions.getOrDefault(k, 0L) < m.version()) {
                s.global.remove(k);
                s.versions.put(k, m.version()); // a tombstone: an older put of this key loses
            } else {
                staleIgnored++;
            }
        }
        Shard s = shards.get(newShard);
        Key k = Key.of(m.newUser(), m.rowId());
        if (!config.versioned() || s.versions.getOrDefault(k, 0L) < m.version()) {
            s.global.put(k, new long[] {m.amount(), m.version()});
            s.versions.put(k, m.version());
        } else {
            staleIgnored++;
        }
        appliedMessages++;
        return true;
    }

    // ------------------------------------------------------------------ reads

    /**
     * Orders of a user through the local indexes: every shard is asked.
     *
     * @param userId       the user
     * @param allowPartial answer without a down shard (flagged partial) instead of failing
     * @return the outcome
     */
    public QueryResult queryLocal(long userId, boolean allowPartial) {
        List<Integer> touched = new ArrayList<>();
        List<Order> out = new ArrayList<>();
        boolean partial = false;
        int entries = 0;
        for (int s = 0; s < shards.size(); s++) {
            Shard sh = touch(s, touched);
            if (sh.down) {
                if (!allowPartial) {
                    return new QueryResult(List.of(), touched, true, "shard " + s + " is down", entries, 0);
                }
                partial = true;
                continue;
            }
            for (long id : sh.local.subMap(Key.of(userId), true, Key.upperBound(2, userId), true).values()) {
                out.add(sh.rows.get(id));
                entries++;
            }
        }
        out.sort((a, b) -> Long.compare(a.id(), b.id()));
        return new QueryResult(out, touched, partial, null, entries, 0);
    }

    /**
     * Orders of a user through the global index: one index shard, then the rows' shards (none if
     * {@code covering}: the index entry already holds id and amount). A covering read has no row
     * to check an entry against, so on an asynchronous index it can also return an order that has
     * moved to another user, until the update is applied. A row fetch fails when the row's shard is
     * down.
     *
     * @param userId   the user
     * @param covering answer from the index entries alone
     * @return the outcome
     */
    public QueryResult queryGlobal(long userId, boolean covering) {
        List<Integer> touched = new ArrayList<>();
        int p = map.shardOf(userId);
        Shard is = touch(p, touched);
        if (is.down) {
            return new QueryResult(List.of(), touched, false, "index shard " + p + " is down", 0, 0);
        }
        Map<Key, long[]> hits = is.global.subMap(Key.of(userId), true, Key.upperBound(2, userId), true);
        List<Order> out = new ArrayList<>();
        int dropped = 0;
        for (Map.Entry<Key, long[]> e : hits.entrySet()) {
            long id = e.getKey().part(1);
            if (covering) {
                out.add(new Order(id, userId, e.getValue()[0], e.getValue()[1]));
                continue;
            }
            int home = map.shardOf(id);
            Shard rs = touch(home, touched);
            if (rs.down) {
                // The index knows the row exists: leaving it out silently would be a wrong answer.
                return new QueryResult(List.of(), touched, true, "shard " + home + " is down", hits.size(), dropped);
            }
            Order row = rs.rows.get(id);
            if (row == null) {
                dropped++;
                continue;
            }
            if (config.recheck() && row.userId() != userId) {
                dropped++; // the index entry is stale: the row moved to another user
                continue;
            }
            out.add(row);
        }
        out.sort((a, b) -> Long.compare(a.id(), b.id()));
        return new QueryResult(out, touched, false, null, hits.size(), dropped);
    }

    /**
     * One order from its home shard (no request is counted; for checks and examples).
     *
     * @param id the order
     * @return the order, or null
     */
    public Order row(long id) {
        return shards.get(map.shardOf(id)).rows.get(id);
    }

    /**
     * The true answer, from the rows themselves (no shard is "asked"; for checks).
     *
     * @param userId the user
     * @return the user's orders by id
     */
    public List<Order> truth(long userId) {
        List<Order> out = new ArrayList<>();
        for (Shard s : shards) {
            for (Order o : s.rows.values()) {
                if (o.userId() == userId) {
                    out.add(o);
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.id(), b.id()));
        return out;
    }

    /**
     * Global index entries that do not match a row (stale), without counting requests.
     *
     * @return entries pointing at a row of another user or at no row
     */
    public long ghostEntries() {
        long n = 0;
        for (Shard s : shards) {
            for (Key k : s.global.keySet()) {
                Order o = shards.get(map.shardOf(k.part(1))).rows.get(k.part(1));
                if (o == null || o.userId() != k.part(0)) {
                    n++;
                }
            }
        }
        return n;
    }

    /** @return rows with no global index entry (missing), without counting requests */
    public long missingEntries() {
        long n = 0;
        for (Shard s : shards) {
            for (Order o : s.rows.values()) {
                if (!shards.get(map.shardOf(o.userId())).global.containsKey(Key.of(o.userId(), o.id()))) {
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ growth

    /**
     * Adds shards: moves the fewest slots, then the rows of moved slots (with their local index
     * entries) and the global index entries of moved slots.
     *
     * @param newCount the new number of shards
     * @return what moved
     */
    public GrowResult grow(int newCount) {
        int oldCount = shards.size();
        List<ShardMap.Move> moves = map.grow(newCount);
        while (shards.size() < newCount) {
            shards.add(new Shard());
        }
        TreeSet<Integer> moved = new TreeSet<>();
        for (ShardMap.Move m : moves) {
            moved.add(m.slot());
        }
        long rowsMoved = 0;
        long entriesMoved = 0;
        long total = 0;
        long modN = 0;
        for (int s = 0; s < oldCount; s++) {
            Shard from = shards.get(s);
            List<Order> leaving = new ArrayList<>();
            for (Order o : from.rows.values()) {
                total++;
                if (Long.remainderUnsigned(com.tutorials.indexing.support.Hashing.fmix64(o.id()), oldCount)
                        != Long.remainderUnsigned(com.tutorials.indexing.support.Hashing.fmix64(o.id()), newCount)) {
                    modN++;
                }
                if (moved.contains(map.slotOf(o.id()))) {
                    leaving.add(o);
                }
            }
            for (Order o : leaving) {
                from.rows.remove(o.id());
                from.local.remove(Key.of(o.userId(), o.id()));
                Shard to = shards.get(map.shardOf(o.id()));
                to.rows.put(o.id(), o);
                to.local.put(Key.of(o.userId(), o.id()), o.id());
                rowsMoved++;
            }
            List<Map.Entry<Key, long[]>> entries = new ArrayList<>();
            for (Map.Entry<Key, long[]> e : from.global.entrySet()) {
                if (moved.contains(map.slotOf(e.getKey().part(0)))) {
                    // copy: a TreeMap reuses its entry objects when others are removed
                    entries.add(Map.entry(e.getKey(), e.getValue()));
                }
            }
            for (Map.Entry<Key, long[]> e : entries) {
                from.global.remove(e.getKey());
                Shard to = shards.get(map.shardOf(e.getKey().part(0)));
                to.global.put(e.getKey(), e.getValue());
                entriesMoved++;
            }
            List<Map.Entry<Key, Long>> versions = new ArrayList<>();
            for (Map.Entry<Key, Long> e : from.versions.entrySet()) {
                if (moved.contains(map.slotOf(e.getKey().part(0)))) {
                    versions.add(Map.entry(e.getKey(), e.getValue()));
                }
            }
            for (Map.Entry<Key, Long> e : versions) {
                from.versions.remove(e.getKey());
                shards.get(map.shardOf(e.getKey().part(0))).versions.merge(e.getKey(), e.getValue(), Math::max);
            }
        }
        return new GrowResult(moves.size(), rowsMoved, entriesMoved, total, modN);
    }

    // ------------------------------------------------------------------ counters

    /** @return async index messages not yet applied */
    public int pending() {
        return outbox.size();
    }

    /**
     * Age of the oldest message not yet applied: the index lag right now.
     *
     * @param now current time
     * @return microseconds, 0 when nothing is pending
     */
    public long oldestPendingAgeMicros(long now) {
        long oldest = Long.MAX_VALUE;
        for (Msg m : outbox) {
            oldest = Math.min(oldest, m.enqueuedAt());
        }
        return oldest == Long.MAX_VALUE ? 0 : Math.max(0, now - oldest);
    }

    /**
     * Age of the oldest message that {@link #deliver} would apply at {@code now}: how late the
     * index update really is, however late the applier runs.
     *
     * @param now current time
     * @return microseconds, 0 when nothing is due
     */
    public long oldestDueAgeMicros(long now) {
        long age = 0;
        for (Msg m : outbox) {
            if (m.deliverAt() <= now) {
                age = Math.max(age, now - m.enqueuedAt());
            }
        }
        return age;
    }

    /** @return requests per shard so far */
    public long[] requestsPerShard() {
        long[] r = new long[shards.size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = shards.get(i).requests;
        }
        return r;
    }

    /** @return writes that touched two shards before the acknowledgement */
    public long crossShardWrites() {
        return crossShardWrites;
    }

    /** @return async messages re-sent after a refusal */
    public long retries() {
        return retries;
    }

    /** @return duplicate messages injected */
    public long duplicates() {
        return duplicates;
    }

    /** @return index changes applied */
    public long appliedMessages() {
        return appliedMessages;
    }

    /** @return message halves ignored because a newer version was already applied */
    public long staleIgnored() {
        return staleIgnored;
    }

    /** @return the largest delay of an index message, from the write to the moment it was due, microseconds */
    public long maxLagMicros() {
        return maxLagMicros;
    }

    /** @return the mean delay of an index message, from the write to the moment it was due, microseconds */
    public double meanLagMicros() {
        return lagSamples == 0 ? 0 : (double) lagTotal / lagSamples;
    }

    /** @return rows in total */
    public long rows() {
        long n = 0;
        for (Shard s : shards) {
            n += s.rows.size();
        }
        return n;
    }
}
