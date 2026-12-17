package com.tutorials.payments.sharding;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Routes a ledger account to a shard through a fixed number of slots.
 *
 * <p>Routing is {@code account -> slot -> shard}: the slot is
 * {@code fnv1a(account) mod SLOTS} and never changes; only the slot-to-shard table changes
 * when shards are added or removed. {@link #rebalance} moves the fewest slots that even out
 * the load, so growing from 4 to 5 shards moves about one fifth of the accounts, where
 * {@code hash mod shards} would move about four fifths (see {@link #movedByModulo}). Every
 * moved account has to be carried over with its balance, so moving fewer matters.
 *
 * <p>All entries that touch one merchant account live on one shard, which keeps a capture
 * (debit the shard's receivable, credit the merchant, credit our fee) a single-shard,
 * single-transaction operation. The price is that one hot merchant is one row on one shard;
 * {@link ShardedLedger#splitHotAccount} spreads it over sub-accounts.
 *
 * <p>Immutable: {@link #rebalance} returns a new map.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardMap {

    /** Number of slots. More slots give a finer balance; 256 is plenty for 64 shards. */
    public static final int SLOTS = 256;

    private final int[] owner;
    private final int shards;

    private ShardMap(int[] owner, int shards) {
        this.owner = owner;
        this.shards = shards;
    }

    /**
     * The initial map: slot {@code s} belongs to shard {@code s mod shards}.
     *
     * @param shards number of shards, 1 to {@link #SLOTS}
     * @return the map
     */
    public static ShardMap of(int shards) {
        requireValid(shards);
        int[] owner = new int[SLOTS];
        for (int s = 0; s < SLOTS; s++) {
            owner[s] = s % shards;
        }
        return new ShardMap(owner, shards);
    }

    private static void requireValid(int shards) {
        if (shards < 1 || shards > SLOTS) {
            throw new IllegalArgumentException("shards must be between 1 and " + SLOTS);
        }
    }

    /**
     * Stable 32-bit FNV-1a hash of the UTF-8 bytes (the same on every JVM, unlike
     * {@code String.hashCode} combined with a random seed in some languages).
     *
     * @param account the account
     * @return a non-negative hash
     */
    public static int hash(String account) {
        int h = 0x811c9dc5;
        for (byte b : account.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x01000193;
        }
        return h & 0x7fffffff;
    }

    /**
     * @param account the account
     * @return its slot, fixed forever
     */
    public static int slotOf(String account) {
        return hash(account) % SLOTS;
    }

    /**
     * @param account the account
     * @return the shard that owns it
     */
    public int shardOf(String account) {
        return owner[slotOf(account)];
    }

    /** @return the number of shards */
    public int shards() {
        return shards;
    }

    /** @return how many slots each shard owns */
    public int[] slotsPerShard() {
        int[] count = new int[shards];
        for (int p : owner) {
            count[p]++;
        }
        return count;
    }

    /**
     * Moves the fewest slots so that every one of {@code newShards} shards owns
     * {@code SLOTS / newShards} slots (one more for the first few when it does not
     * divide). Slots stay where they are unless their shard is gone or over quota.
     *
     * @param newShards the new shard count
     * @return the new map
     */
    public ShardMap rebalance(int newShards) {
        requireValid(newShards);
        int[] quota = new int[newShards];
        for (int p = 0; p < newShards; p++) {
            quota[p] = SLOTS / newShards + (p < SLOTS % newShards ? 1 : 0);
        }
        int[] next = new int[SLOTS];
        Arrays.fill(next, -1);
        int[] used = new int[newShards];
        for (int s = 0; s < SLOTS; s++) {
            int p = owner[s];
            if (p < newShards && used[p] < quota[p]) {
                next[s] = p;
                used[p]++;
            }
        }
        int target = 0;
        for (int s = 0; s < SLOTS; s++) {
            if (next[s] == -1) {
                while (used[target] >= quota[target]) {
                    target++;
                }
                next[s] = target;
                used[target]++;
            }
        }
        return new ShardMap(next, newShards);
    }

    /**
     * @param other another map
     * @return how many slots have a different owner in {@code other}
     */
    public int slotsMovedTo(ShardMap other) {
        int moved = 0;
        for (int s = 0; s < SLOTS; s++) {
            if (owner[s] != other.owner[s]) {
                moved++;
            }
        }
        return moved;
    }

    /**
     * What naive routing would move: accounts whose {@code hash mod from} differs from
     * {@code hash mod to}.
     *
     * @param accounts the accounts
     * @param from      shards before
     * @param to        shards after
     * @return how many of them would change shard
     */
    public static int movedByModulo(Iterable<String> accounts, int from, int to) {
        int moved = 0;
        for (String id : accounts) {
            if (hash(id) % from != hash(id) % to) {
                moved++;
            }
        }
        return moved;
    }
}
