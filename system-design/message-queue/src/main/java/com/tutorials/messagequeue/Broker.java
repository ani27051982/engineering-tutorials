package com.tutorials.messagequeue;

import com.tutorials.messagequeue.group.Assignor;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.RecordMetadata;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.Topic;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The composition root: one in-memory broker holding topics, consumer groups and
 * SQS-style queues, all sharing one injected clock.
 *
 * <p>A real cluster spreads partitions over many brokers with replicas; one process is
 * enough to show every idea of the five examples. The replicated topics of the "going
 * deeper" part live in {@link #cluster()}: three simulated brokers in this process, with
 * leaders, followers, an in-sync replica set and a high watermark per partition.
 *
 * @author Animesh Kumar Dubey
 */
public final class Broker {

    private final Clock clock;
    private final Map<String, Topic> topics = new ConcurrentHashMap<>();
    private final Map<String, ConsumerGroup> groups = new ConcurrentHashMap<>();
    private final Map<String, VisibilityQueue> queues = new ConcurrentHashMap<>();
    private final ReplicationCluster cluster;

    /**
     * Creates an empty broker.
     *
     * @param clock injected clock (timestamps, session timeouts, retention, visibility)
     */
    public Broker(Clock clock) {
        this.clock = clock;
        this.cluster = new ReplicationCluster(3, clock::millis);
    }

    /**
     * Creates a topic.
     *
     * @param name       topic name
     * @param partitions partition count
     * @param policy     segment size and retention
     * @return the topic
     * @throws IllegalStateException if it already exists
     */
    public Topic createTopic(String name, int partitions, RetentionPolicy policy) {
        Topic topic = new Topic(name, partitions, policy);
        if (topics.putIfAbsent(name, topic) != null) {
            throw new IllegalStateException("topic " + name + " already exists");
        }
        return topic;
    }

    /**
     * @param name topic name
     * @return the topic
     * @throws NoSuchElementException if there is none
     */
    public Topic topic(String name) {
        Topic t = topics.get(name);
        if (t == null) {
            throw new NoSuchElementException("no topic " + name);
        }
        return t;
    }

    /** @return topics by name, sorted */
    public Map<String, Topic> topics() {
        return new TreeMap<>(topics);
    }

    /**
     * Produces one record, stamped with the broker clock.
     *
     * @param topic topic name
     * @param key   optional key
     * @param value payload
     * @return partition and offset
     */
    public RecordMetadata produce(String topic, String key, String value) {
        return topic(topic).append(key, value, clock.millis());
    }

    /**
     * Reads a partition directly, without a group (a "simple consumer").
     *
     * @param topic     topic name
     * @param partition partition number
     * @param offset    first offset
     * @param max       maximum records
     * @return records in offset order
     */
    public List<Record> fetch(String topic, int partition, long offset, int max) {
        return topic(topic).partition(partition).read(offset, max);
    }

    /**
     * Creates a consumer group.
     *
     * @param groupId        group name
     * @param topics         subscribed topics (must exist)
     * @param assignor       {@code range} or {@code roundrobin}
     * @param sessionTimeout silence after which a member is removed
     * @param reset          start position without a usable committed offset
     * @return the group
     */
    public ConsumerGroup createGroup(String groupId, List<String> topics, String assignor, Duration sessionTimeout,
                                     OffsetReset reset) {
        if (groupId == null || groupId.isBlank()) {
            throw new IllegalArgumentException("groupId is required");
        }
        ConsumerGroup group = new ConsumerGroup(groupId, topics, Assignor.named(assignor), this::topic, clock,
                sessionTimeout, reset);
        if (groups.putIfAbsent(groupId, group) != null) {
            throw new IllegalStateException("group " + groupId + " already exists");
        }
        return group;
    }

    /**
     * @param groupId group name
     * @return the group
     * @throws NoSuchElementException if there is none
     */
    public ConsumerGroup group(String groupId) {
        ConsumerGroup g = groups.get(groupId);
        if (g == null) {
            throw new NoSuchElementException("no group " + groupId);
        }
        return g;
    }

    /**
     * Creates an SQS-style queue, optionally with a dead letter queue
     * ({@code <name>-dlq}) created alongside it.
     *
     * @param name              queue name
     * @param visibilityTimeout default lease length
     * @param maxReceiveCount   receives before the DLQ; 0 means no DLQ
     * @return the queue
     */
    public VisibilityQueue createQueue(String name, Duration visibilityTimeout, int maxReceiveCount) {
        if (maxReceiveCount < 0) {
            throw new IllegalArgumentException("maxReceiveCount must be >= 0");
        }
        VisibilityQueue dlq = null;
        if (maxReceiveCount > 0) {
            dlq = new VisibilityQueue(name + "-dlq", clock, visibilityTimeout, 0, null);
        }
        VisibilityQueue queue = new VisibilityQueue(name, clock, visibilityTimeout, maxReceiveCount, dlq);
        synchronized (queues) {
            if (queues.containsKey(name) || (dlq != null && queues.containsKey(dlq.name()))) {
                throw new IllegalStateException("queue " + name + " already exists");
            }
            queues.put(name, queue);
            if (dlq != null) {
                queues.put(dlq.name(), dlq);
            }
        }
        return queue;
    }

    /**
     * @param name queue name
     * @return the queue
     * @throws NoSuchElementException if there is none
     */
    public VisibilityQueue queue(String name) {
        VisibilityQueue q = queues.get(name);
        if (q == null) {
            throw new NoSuchElementException("no queue " + name);
        }
        return q;
    }

    /**
     * Runs retention on every partition (a real broker does this on a timer).
     *
     * @return segments deleted
     */
    public int applyRetention() {
        long now = clock.millis();
        int deleted = 0;
        for (Topic t : topics.values()) {
            for (var p : t.partitions()) {
                deleted += p.applyRetention(now);
            }
        }
        return deleted;
    }

    /** @return consumer groups by name, sorted */
    public Map<String, ConsumerGroup> groups() {
        return new TreeMap<>(groups);
    }

    /** @return the three-broker replicated cluster (going deeper: replication and failover) */
    public ReplicationCluster cluster() {
        return cluster;
    }

    /** @return the broker clock */
    public Clock clock() {
        return clock;
    }
}
