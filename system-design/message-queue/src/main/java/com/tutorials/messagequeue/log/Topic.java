package com.tutorials.messagequeue.log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A named set of partitions that share a retention policy (example 1).
 *
 * <p>Ordering is per partition only: two records with different keys may be read in
 * either order, two records with the same key never.
 *
 * @author Animesh Kumar Dubey
 */
public final class Topic {

    private final String name;
    private final List<PartitionLog> partitions;
    private final Partitioner partitioner = new Partitioner();

    /**
     * Creates a topic.
     *
     * @param name       topic name (letters, digits, '.', '_' or '-')
     * @param partitions number of partitions, 1 to 1024
     * @param policy     segment size and retention for every partition
     */
    public Topic(String name, int partitions, RetentionPolicy policy) {
        if (name == null || !name.matches("[A-Za-z0-9._-]{1,100}")) {
            throw new IllegalArgumentException("topic name must be 1-100 of [A-Za-z0-9._-]");
        }
        if (partitions < 1 || partitions > 1024) {
            throw new IllegalArgumentException("partitions must be between 1 and 1024");
        }
        this.name = name;
        List<PartitionLog> logs = new ArrayList<>();
        for (int p = 0; p < partitions; p++) {
            logs.add(new PartitionLog(new TopicPartition(name, p), policy));
        }
        this.partitions = Collections.unmodifiableList(logs);
    }

    /**
     * Appends to the partition chosen by the key.
     *
     * @param key       optional key
     * @param value     payload
     * @param timestamp append time in epoch milliseconds
     * @return where it was stored
     */
    public RecordMetadata append(String key, String value, long timestamp) {
        int p = partitioner.partition(key, partitions.size());
        Record r = partitions.get(p).append(key, value, timestamp);
        return new RecordMetadata(new TopicPartition(name, p), r.offset(), timestamp);
    }

    /** @return topic name */
    public String name() {
        return name;
    }

    /** @return number of partitions */
    public int partitionCount() {
        return partitions.size();
    }

    /**
     * @param partition partition number
     * @return that partition's log
     */
    public PartitionLog partition(int partition) {
        if (partition < 0 || partition >= partitions.size()) {
            throw new IllegalArgumentException("no partition " + partition + " in " + name);
        }
        return partitions.get(partition);
    }

    /** @return every partition, in order */
    public List<PartitionLog> partitions() {
        return partitions;
    }
}
