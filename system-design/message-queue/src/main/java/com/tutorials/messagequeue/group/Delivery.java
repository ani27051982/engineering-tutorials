package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.TopicPartition;

/**
 * A record handed to a group member by {@link ConsumerGroup#poll}.
 *
 * @param partition where it came from
 * @param record    the record itself (its offset is the one to commit {@code + 1})
 *
 * @author Animesh Kumar Dubey
 */
public record Delivery(TopicPartition partition, Record record) {
}
