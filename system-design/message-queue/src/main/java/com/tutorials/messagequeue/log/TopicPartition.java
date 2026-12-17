package com.tutorials.messagequeue.log;

/**
 * Names one partition of one topic, the unit of ordering, assignment and offsets.
 *
 * @param topic     topic name
 * @param partition partition number, 0-based
 *
 * @author Animesh Kumar Dubey
 */
public record TopicPartition(String topic, int partition) implements Comparable<TopicPartition> {

    /** Validates the fields. */
    public TopicPartition {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("topic is required");
        }
        if (partition < 0) {
            throw new IllegalArgumentException("partition must be >= 0");
        }
    }

    /** Sorts by topic, then partition: the order both assignors rely on. */
    @Override
    public int compareTo(TopicPartition other) {
        int byTopic = topic.compareTo(other.topic);
        return byTopic != 0 ? byTopic : Integer.compare(partition, other.partition);
    }

    /** @return Kafka's usual spelling, for example {@code orders-2} */
    @Override
    public String toString() {
        return topic + "-" + partition;
    }
}
