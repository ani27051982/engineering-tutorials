package com.tutorials.eventsourcing.store;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Routes a stream (aggregate id) to a partition through a fixed number of slots.
 *
 * <p>Routing is {@code stream -> slot -> partition}: the slot is
 * {@code fnv1a(streamId) mod SLOTS} and never changes; only the slot-to-partition table
 * changes when partitions are added or removed. {@link #rebalance} moves the fewest
 * slots that even out the load, so growing from 4 to 5 partitions moves about one fifth
 * of the streams. Routing with {@code hash mod partitions} instead moves about four
 * fifths (see {@link #movedByModulo}), and every moved stream has to be copied with its
 * whole history. Kafka-style "partition = hash mod N" works for a log whose old data
 * expires; an event store keeps history forever, so it needs slots (Cassandra's virtual
 * nodes, Redis Cluster's 16,384 hash slots, DynamoDB's partition splits).
 *
 * <p>All events of one stream live in one partition, which is what keeps the expected
 * version check a local, single-partition operation. The price is that one hot stream
 * can never be spread: it is a single writer whatever the partition count.
 *
 * <p>Immutable: {@link #rebalance} returns a new map.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionMap {

    /** Number of slots. More slots give a finer balance; 256 is plenty for 64 partitions. */
    public static final int SLOTS = 256;

    private final int[] owner;
    private final int partitions;

    private PartitionMap(int[] owner, int partitions) {
        this.owner = owner;
        this.partitions = partitions;
    }

    /**
     * The initial map: slot {@code s} belongs to partition {@code s mod partitions}.
     *
     * @param partitions number of partitions, 1 to {@link #SLOTS}
     * @return the map
     */
    public static PartitionMap of(int partitions) {
        requireValid(partitions);
        int[] owner = new int[SLOTS];
        for (int s = 0; s < SLOTS; s++) {
            owner[s] = s % partitions;
        }
        return new PartitionMap(owner, partitions);
    }

    private static void requireValid(int partitions) {
        if (partitions < 1 || partitions > SLOTS) {
            throw new IllegalArgumentException("partitions must be between 1 and " + SLOTS);
        }
    }

    /**
     * Stable 32-bit FNV-1a hash of the UTF-8 bytes (the same on every JVM, unlike
     * {@code String.hashCode} combined with a random seed in some languages).
     *
     * @param streamId the stream
     * @return a non-negative hash
     */
    public static int hash(String streamId) {
        int h = 0x811c9dc5;
        for (byte b : streamId.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x01000193;
        }
        return h & 0x7fffffff;
    }

    /**
     * @param streamId the stream
     * @return its slot, fixed forever
     */
    public static int slotOf(String streamId) {
        return hash(streamId) % SLOTS;
    }

    /**
     * @param streamId the stream
     * @return the partition that owns it
     */
    public int partitionOf(String streamId) {
        return owner[slotOf(streamId)];
    }

    /** @return the number of partitions */
    public int partitions() {
        return partitions;
    }

    /** @return how many slots each partition owns */
    public int[] slotsPerPartition() {
        int[] count = new int[partitions];
        for (int p : owner) {
            count[p]++;
        }
        return count;
    }

    /**
     * Moves the fewest slots so that every one of {@code newPartitions} partitions owns
     * {@code SLOTS / newPartitions} slots (one more for the first few when it does not
     * divide). Slots stay where they are unless their partition is gone or over quota.
     *
     * @param newPartitions the new partition count
     * @return the new map
     */
    public PartitionMap rebalance(int newPartitions) {
        requireValid(newPartitions);
        int[] quota = new int[newPartitions];
        for (int p = 0; p < newPartitions; p++) {
            quota[p] = SLOTS / newPartitions + (p < SLOTS % newPartitions ? 1 : 0);
        }
        int[] next = new int[SLOTS];
        Arrays.fill(next, -1);
        int[] used = new int[newPartitions];
        for (int s = 0; s < SLOTS; s++) {
            int p = owner[s];
            if (p < newPartitions && used[p] < quota[p]) {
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
        return new PartitionMap(next, newPartitions);
    }

    /**
     * @param other another map
     * @return how many slots have a different owner in {@code other}
     */
    public int slotsMovedTo(PartitionMap other) {
        int moved = 0;
        for (int s = 0; s < SLOTS; s++) {
            if (owner[s] != other.owner[s]) {
                moved++;
            }
        }
        return moved;
    }

    /**
     * What naive routing would move: streams whose {@code hash mod from} differs from
     * {@code hash mod to}.
     *
     * @param streamIds the streams
     * @param from      partitions before
     * @param to        partitions after
     * @return how many of them would change partition
     */
    public static int movedByModulo(Iterable<String> streamIds, int from, int to) {
        int moved = 0;
        for (String id : streamIds) {
            if (hash(id) % from != hash(id) % to) {
                moved++;
            }
        }
        return moved;
    }
}
