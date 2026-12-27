package com.tutorials.indexing.shard;

import com.tutorials.indexing.support.Hashing;
import java.util.ArrayList;
import java.util.List;

/**
 * Routes keys to shards through a fixed number of hash slots (Redis Cluster has 16,384, many
 * databases a few hundred "virtual shards"): {@code slot = hash(key) mod slots}, then a table
 * from slot to shard. Adding shards moves whole slots, only as many as needed to even out the
 * load, so only the keys of the moved slots move (about {@code 1 - old/new} of them), instead of
 * nearly all keys with {@code hash mod shards}.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardMap {

    /**
     * One slot handed to another shard.
     *
     * @param slot the slot
     * @param from its old shard
     * @param to   its new shard
     */
    public record Move(int slot, int from, int to) {
    }

    private final int[] owner;
    private int shards;

    /**
     * Slots dealt round-robin to the shards.
     *
     * @param shards number of shards
     * @param slots  number of slots, at least the number of shards
     */
    public ShardMap(int shards, int slots) {
        if (shards < 1 || slots < shards) {
            throw new IllegalArgumentException("need 1 or more shards and at least as many slots");
        }
        this.owner = new int[slots];
        this.shards = shards;
        for (int s = 0; s < slots; s++) {
            owner[s] = s % shards;
        }
    }

    /** @return number of shards */
    public int shards() {
        return shards;
    }

    /** @return number of slots */
    public int slots() {
        return owner.length;
    }

    /**
     * The slot of a key.
     *
     * @param key a row id or an indexed value
     * @return 0 to slots - 1
     */
    public int slotOf(long key) {
        return Hashing.bucket(key, owner.length);
    }

    /**
     * The shard of a key.
     *
     * @param key a row id or an indexed value
     * @return 0 to shards - 1
     */
    public int shardOf(long key) {
        return owner[slotOf(key)];
    }

    /**
     * The shard that owns a slot.
     *
     * @param slot the slot
     * @return its shard
     */
    public int ownerOf(int slot) {
        return owner[slot];
    }

    /**
     * Adds shards and moves the fewest slots that leave every shard with {@code floor} or
     * {@code ceil(slots / shards)} slots: each new shard takes slots, one at a time, from the
     * shard that holds the most, until it has {@code floor}; then slots of shards that still hold
     * more than {@code ceil} go to the new shards that hold the fewest.
     *
     * @param newCount the new number of shards
     * @return the slots that moved
     */
    public List<Move> grow(int newCount) {
        if (newCount < shards) {
            throw new IllegalArgumentException("only growing is supported");
        }
        int[] count = new int[newCount];
        for (int o : owner) {
            count[o]++;
        }
        int floor = owner.length / newCount;
        List<Move> moves = new ArrayList<>();
        for (int to = shards; to < newCount; to++) {
            while (count[to] < floor) {
                moves.add(move(fullest(count), to, count));
            }
        }
        int ceil = (owner.length + newCount - 1) / newCount;
        while (count[fullest(count)] > ceil) {
            int to = shards;
            for (int s = shards + 1; s < newCount; s++) {
                if (count[s] < count[to]) {
                    to = s;
                }
            }
            moves.add(move(fullest(count), to, count));
        }
        shards = newCount;
        return moves;
    }

    private static int fullest(int[] count) {
        int f = 0;
        for (int s = 1; s < count.length; s++) {
            if (count[s] > count[f]) {
                f = s;
            }
        }
        return f;
    }

    /** Hands the last slot of {@code from} to {@code to}. */
    private Move move(int from, int to, int[] count) {
        int slot = owner.length - 1;
        while (owner[slot] != from) {
            slot--;
        }
        owner[slot] = to;
        count[from]--;
        count[to]++;
        return new Move(slot, from, to);
    }
}
