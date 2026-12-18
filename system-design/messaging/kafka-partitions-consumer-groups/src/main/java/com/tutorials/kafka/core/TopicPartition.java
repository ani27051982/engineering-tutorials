package com.tutorials.kafka.core;

/**
 * One partition of one topic, the unit of ordering, replication, assignment and lag.
 *
 * @param topic     topic name
 * @param partition partition number, 0 to partitions - 1
 * @author Animesh Kumar Dubey
 */
public record TopicPartition(String topic, int partition) implements Comparable<TopicPartition> {

    @Override
    public int compareTo(TopicPartition o) {
        int c = topic.compareTo(o.topic);
        return c != 0 ? c : Integer.compare(partition, o.partition);
    }

    /** @return {@code topic-partition}, the way Kafka tools print it */
    @Override
    public String toString() {
        return topic + "-" + partition;
    }

    /**
     * Parses {@code topic-partition}.
     *
     * @param s for example {@code orders-3}
     * @return the partition
     */
    public static TopicPartition parse(String s) {
        int dash = s.lastIndexOf('-');
        if (dash <= 0 || dash == s.length() - 1) {
            throw new IllegalArgumentException("expected topic-partition, got " + s);
        }
        try {
            return new TopicPartition(s.substring(0, dash), Integer.parseInt(s.substring(dash + 1)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("expected topic-partition, got " + s);
        }
    }
}
