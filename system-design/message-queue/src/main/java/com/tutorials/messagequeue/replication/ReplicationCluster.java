package com.tutorials.messagequeue.replication;

import com.tutorials.messagequeue.log.Partitioner;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * A small cluster of brokers holding replicated topics, plus the controller's job:
 * notice a dead broker, elect new leaders, put leadership back on the preferred replica.
 *
 * <p>Replica placement spreads leaders: partition {@code p} gets brokers
 * {@code p, p+1, ..., p+rf-1} (mod the broker count), so with 3 brokers and 6 partitions
 * each broker leads two partitions and follows four. A broker failure moves only its own
 * leaderships, to brokers that already hold a full copy.
 *
 * <p>Every method is synchronized: the controller is a single decision maker (in Kafka a
 * KRaft quorum elects one active controller and fences the others by epoch).
 *
 * @author Animesh Kumar Dubey
 */
public final class ReplicationCluster {

    /** Producer id of a plain (not idempotent) producer. */
    public static final long NO_PRODUCER_ID = -1;
    /** Default {@code replica.lag.time.max.ms} for topics created over HTTP (Kafka's is 30 s). */
    public static final long DEFAULT_REPLICA_LAG_MS = 10_000;

    private final int brokerCount;
    private final boolean[] alive;
    private final LongSupplier nowMs;
    private final Map<String, List<ReplicatedPartition>> topics = new TreeMap<>();
    private final Map<String, Partitioner> partitioners = new ConcurrentHashMap<>();
    private long nextProducerId = 1;

    /**
     * Creates a cluster with every broker up.
     *
     * @param brokers number of brokers, at least 1
     * @param nowMs   time source in epoch milliseconds (a virtual clock in tests)
     */
    public ReplicationCluster(int brokers, LongSupplier nowMs) {
        if (brokers < 1) {
            throw new IllegalArgumentException("a cluster needs at least one broker");
        }
        this.brokerCount = brokers;
        this.alive = new boolean[brokers];
        java.util.Arrays.fill(alive, true);
        this.nowMs = nowMs;
    }

    /**
     * Creates a replicated topic.
     *
     * @param name              topic name
     * @param partitions        partition count
     * @param replicationFactor copies of each partition, at most the broker count
     * @param minInsyncReplicas smallest ISR that accepts {@code acks=all}
     * @param unclean           allow unclean leader election
     * @param replicaLagMs      {@code replica.lag.time.max.ms}
     * @return the partitions
     */
    public synchronized List<ReplicatedPartition> createTopic(String name, int partitions, int replicationFactor,
                                                              int minInsyncReplicas, boolean unclean,
                                                              long replicaLagMs) {
        if (name == null || !name.matches("[A-Za-z0-9._-]{1,100}")) {
            throw new IllegalArgumentException("topic name must be 1-100 of [A-Za-z0-9._-]");
        }
        if (partitions < 1 || partitions > 1024) {
            throw new IllegalArgumentException("partitions must be between 1 and 1024");
        }
        if (replicationFactor < 1 || replicationFactor > brokerCount) {
            throw new IllegalArgumentException("replicationFactor must be between 1 and " + brokerCount);
        }
        if (topics.containsKey(name)) {
            throw new IllegalStateException("topic " + name + " already exists");
        }
        List<ReplicatedPartition> out = new ArrayList<>();
        for (int p = 0; p < partitions; p++) {
            List<Integer> replicas = new ArrayList<>();
            for (int i = 0; i < replicationFactor; i++) {
                replicas.add((p + i) % brokerCount);
            }
            out.add(new ReplicatedPartition(new com.tutorials.messagequeue.log.TopicPartition(name, p), replicas,
                    minInsyncReplicas, unclean, replicaLagMs, nowMs.getAsLong()));
        }
        topics.put(name, Collections.unmodifiableList(out));
        partitioners.put(name, new Partitioner());
        return out;
    }

    /**
     * @param topic topic name
     * @return its partitions
     */
    public synchronized List<ReplicatedPartition> topic(String topic) {
        List<ReplicatedPartition> t = topics.get(topic);
        if (t == null) {
            throw new NoSuchElementException("no replicated topic " + topic);
        }
        return t;
    }

    /** @return topic names, sorted */
    public synchronized List<String> topicNames() {
        return List.copyOf(topics.keySet());
    }

    /**
     * @param topic     topic name
     * @param partition partition number
     * @return the partition
     */
    public synchronized ReplicatedPartition partition(String topic, int partition) {
        List<ReplicatedPartition> t = topic(topic);
        if (partition < 0 || partition >= t.size()) {
            throw new IllegalArgumentException("no partition " + partition + " in " + topic);
        }
        return t.get(partition);
    }

    /**
     * Chooses the partition for a key with the same murmur2 rule as the unreplicated log.
     *
     * @param topic topic name
     * @param key   optional key
     * @return partition number
     */
    public synchronized int partitionFor(String topic, String key) {
        return partitioners.get(topic).partition(key, topic(topic).size());
    }

    /**
     * Produces one record to the current leader of the key's partition. With
     * {@code acks=all} the live followers then fetch (twice: once to copy, once to report
     * their new log end) and the request succeeds only if the high watermark passed it.
     *
     * <p>Sequence numbers count per partition, so a retry must reach the partition of the
     * first try. Round robin would pick another one: an idempotent record without a key has
     * to name its partition when the topic has several
     * ({@link #produceTo(String, int, String, String, Acks, long, short, int)}).
     *
     * @param topic         topic name
     * @param key           optional key
     * @param value         payload
     * @param acks          acks setting
     * @param producerId    an id from {@link #initProducerId()} or -1
     * @param producerEpoch producer epoch
     * @param sequence      per-partition sequence number (ignored without producer id)
     * @return the outcome
     */
    public synchronized ProduceResult produce(String topic, String key, String value, Acks acks, long producerId,
                                              short producerEpoch, int sequence) {
        if (producerId != NO_PRODUCER_ID && key == null && topic(topic).size() > 1) {
            throw new IllegalArgumentException("an idempotent record needs a key or a partition, "
                    + "so that a retry goes to the same partition");
        }
        return produceTo(topic, partitionFor(topic, key), key, value, acks, producerId, producerEpoch, sequence);
    }

    /**
     * Produces one record to a partition the producer chose itself.
     *
     * @param topic         topic name
     * @param partition     partition number
     * @param key           optional key (stored, not used to choose the partition)
     * @param value         payload
     * @param acks          acks setting
     * @param producerId    an id from {@link #initProducerId()} or -1
     * @param producerEpoch producer epoch
     * @param sequence      per-partition sequence number (ignored without producer id)
     * @return the outcome
     */
    public synchronized ProduceResult produceTo(String topic, int partition, String key, String value, Acks acks,
                                                long producerId, short producerEpoch, int sequence) {
        if (producerId != NO_PRODUCER_ID && (producerId < 1 || producerId >= nextProducerId)) {
            // An invented id would share its sequence numbers with the producer that is given
            // the same id later, whose records would then look like duplicates.
            throw new IllegalArgumentException("unknown producerId " + producerId + ": ask for one first");
        }
        ReplicatedPartition p = partition(topic, partition);
        ProduceResult r = p.append(ReplicatedPartition.ANY_BROKER, acks, producerId, producerEpoch, sequence,
                List.of(new KeyValue(key, value)), nowMs.getAsLong());
        if (r.ok() && acks == Acks.ALL && p.highWatermark() <= r.lastOffset()) {
            replicate(p);
            replicate(p);
            if (p.highWatermark() <= r.lastOffset()) {
                return new ProduceResult(r.partition(), ProduceError.REQUEST_TIMED_OUT, r.offset(), r.count(),
                        r.duplicate(), p.highWatermark());
            }
            return new ProduceResult(r.partition(), r.error(), r.offset(), r.count(), r.duplicate(),
                    p.highWatermark());
        }
        return r;
    }

    /**
     * Lets every live follower of every partition catch up: one fetch copies what is
     * missing, a second one reports the new log end, which moves the high watermark and
     * brings the follower back into the ISR. There is no lag check here
     * ({@link ReplicatedPartition#maybeShrinkIsr}), because nobody fetches between two calls:
     * after a quiet time every healthy follower would look late.
     *
     * @return records copied
     */
    public synchronized int replicate() {
        int copied = 0;
        for (List<ReplicatedPartition> t : topics.values()) {
            for (ReplicatedPartition p : t) {
                copied += replicate(p);
                replicate(p);
            }
        }
        return copied;
    }

    /** One fetch by each live follower of one partition. */
    private int replicate(ReplicatedPartition p) {
        int leader = p.leader();
        if (leader == ReplicatedPartition.NO_LEADER || !alive[leader]) {
            return 0;
        }
        int copied = 0;
        for (int r : p.replicas()) {
            if (r != leader && alive[r]) {
                copied += p.followerFetch(r, nowMs.getAsLong(), Integer.MAX_VALUE);
            }
        }
        return copied;
    }

    /**
     * Kills a broker; the controller reacts at once (in production after the broker's
     * session times out): new leaders for its partitions, smaller ISRs elsewhere. A
     * broker that is already down stays as it is.
     *
     * @param broker broker id
     */
    public synchronized void crash(int broker) {
        checkBroker(broker);
        if (!alive[broker]) {
            return; // a second "failure" would take the last leader out of the ISR of an offline partition
        }
        alive[broker] = false;
        for (List<ReplicatedPartition> t : topics.values()) {
            for (ReplicatedPartition p : t) {
                p.onBrokerFailure(broker, b -> alive[b], nowMs.getAsLong());
            }
        }
    }

    /**
     * Brings a crashed broker back.
     *
     * @param broker   broker id
     * @param diskLost true when the machine was replaced and the broker starts empty
     * @throws IllegalStateException if the broker is up: emptying the log of a working
     *                               leader would lose records without any failover
     */
    public synchronized void restart(int broker, boolean diskLost) {
        checkBroker(broker);
        if (alive[broker]) {
            throw new IllegalStateException("broker " + broker + " is up; crash it first");
        }
        alive[broker] = true;
        for (List<ReplicatedPartition> t : topics.values()) {
            for (ReplicatedPartition p : t) {
                p.onBrokerRestart(broker, diskLost, nowMs.getAsLong());
            }
        }
    }

    /**
     * Moves leadership back to each partition's preferred replica where it is in sync
     * (Kafka's {@code auto.leader.rebalance.enable}).
     *
     * @return partitions whose leader moved
     */
    public synchronized int electPreferredLeaders() {
        int moved = 0;
        for (List<ReplicatedPartition> t : topics.values()) {
            for (ReplicatedPartition p : t) {
                if (p.electPreferredLeader(b -> alive[b], nowMs.getAsLong())) {
                    moved++;
                }
            }
        }
        return moved;
    }

    /** @return a new idempotent producer id (Kafka's {@code InitProducerId}) */
    public synchronized long initProducerId() {
        return nextProducerId++;
    }

    /**
     * @param broker broker id
     * @return whether it is up
     */
    public synchronized boolean isAlive(int broker) {
        checkBroker(broker);
        return alive[broker];
    }

    /** @return number of brokers */
    public int brokerCount() {
        return brokerCount;
    }

    /** @return partitions with a leader but a short ISR (the first replication alert) */
    public synchronized int underReplicatedPartitions() {
        return (int) all().stream().filter(ReplicatedPartition::underReplicated).count();
    }

    /** @return partitions with no leader at all (page immediately) */
    public synchronized int offlinePartitions() {
        return (int) all().stream().filter(ReplicatedPartition::offline).count();
    }

    /** @return how many partitions each broker leads (skew shows up here after failures) */
    public synchronized Map<Integer, Integer> leadersPerBroker() {
        Map<Integer, Integer> out = new TreeMap<>();
        for (int b = 0; b < brokerCount; b++) {
            out.put(b, 0);
        }
        for (ReplicatedPartition p : all()) {
            if (!p.offline()) {
                out.merge(p.leader(), 1, Integer::sum);
            }
        }
        return out;
    }

    private List<ReplicatedPartition> all() {
        return topics.values().stream().flatMap(List::stream).toList();
    }

    private void checkBroker(int broker) {
        if (broker < 0 || broker >= brokerCount) {
            throw new IllegalArgumentException("no broker " + broker);
        }
    }
}
