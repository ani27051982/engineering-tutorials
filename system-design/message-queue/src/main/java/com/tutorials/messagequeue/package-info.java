/**
 * Message queues, taught with a Kafka-style partitioned log and an SQS-style queue.
 *
 * <p>The five worked examples:
 * <ol>
 *   <li>{@link com.tutorials.messagequeue.log} - a partitioned, append-only log with
 *       offsets and key-based partitioning ({@code Topic}, {@code PartitionLog},
 *       {@code Partitioner});</li>
 *   <li>{@link com.tutorials.messagequeue.group} - consumer groups with range and round
 *       robin assignment, rebalancing when members join, leave or time out;</li>
 *   <li>committed offsets and at-least-once redelivery after a crash
 *       ({@code ConsumerGroup.poll} / {@code commit});</li>
 *   <li>retention by size and by age on an injected clock
 *       ({@code PartitionLog.applyRetention});</li>
 *   <li>{@link com.tutorials.messagequeue.queue} - an SQS-style queue with visibility
 *       timeout, receive count and a dead letter queue.</li>
 * </ol>
 * {@link com.tutorials.messagequeue.Broker} wires them together and
 * {@link com.tutorials.messagequeue.http} serves them over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.messagequeue;
