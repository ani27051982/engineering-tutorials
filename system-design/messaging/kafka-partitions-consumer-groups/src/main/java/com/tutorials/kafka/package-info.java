/**
 * A Kafka-like partitioned log broker built in process (no real Kafka): topics with
 * partitions, each an append-only segmented log with offsets, retention and compaction;
 * leader and follower replicas with an in-sync replica set, acks and a high watermark;
 * a producer with a partitioner, batching, linger, compression, retries and an
 * idempotent mode; consumer groups with a coordinator, heartbeats, three assignors and
 * eager or cooperative rebalancing; and committed offsets with lag. Everything runs on a
 * virtual clock for the simulation and the tests, or in real time behind the HTTP API
 * ({@link com.tutorials.kafka.KafkaApplication}).
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.kafka;
