package com.tutorials.messagequeue.log;

/**
 * What a producer gets back: where its record was stored.
 *
 * @param partition the partition chosen
 * @param offset    the offset assigned
 * @param timestamp the append time in epoch milliseconds
 *
 * @author Animesh Kumar Dubey
 */
public record RecordMetadata(TopicPartition partition, long offset, long timestamp) {
}
