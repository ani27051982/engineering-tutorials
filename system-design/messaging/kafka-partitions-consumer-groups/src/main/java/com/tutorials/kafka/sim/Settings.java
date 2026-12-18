package com.tutorials.kafka.sim;

import com.tutorials.kafka.consumer.Assignor;
import com.tutorials.kafka.consumer.GroupCoordinator;
import com.tutorials.kafka.producer.ProducerConfig;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything a {@link World} run depends on. Times are in microseconds. Public fields with
 * defaults, copied with {@link #copy()}, so a configuration reads as a short list of what
 * differs from the base.
 *
 * @author Animesh Kumar Dubey
 */
public final class Settings {

    /** Row label. */
    public String name = "base";
    /** Random seed. */
    public long seed = 18126;

    /** Brokers. */
    public int brokers = 3;
    /** Partitions of the topic. */
    public int partitions = 12;
    /** Replication factor. */
    public int replicationFactor = 3;
    /** min.insync.replicas. */
    public int minIsr = 2;
    /** unclean.leader.election.enable. */
    public boolean uncleanElection;
    /** replica.lag.time.max.ms. */
    public long replicaLagMaxMicros = 2_000_000;
    /** How long the controller takes to notice a dead broker. */
    public long detectMicros = 500_000;
    /** replica.fetch.wait.max.ms: an empty follower fetch is answered after this. */
    public long replicaFetchWaitMicros = 500_000;

    /** Producer processes. */
    public int producers = 3;
    /** Producer settings. */
    public ProducerConfig producer = ProducerConfig.defaults();
    /** Records per second, all producers together (Poisson arrivals). */
    public double ratePerSec = 20_000;
    /** How long records arrive. */
    public long durationMicros = 15_000_000;
    /** How long the run continues after the last arrival, for consumers to catch up. */
    public long drainMicros = 5_000_000;
    /** Distinct keys. */
    public int keys = 10_000;
    /** Zipf skew of key popularity. */
    public double zipf = 0.6;
    /** Share of records that carry the single hot key (0 for none). */
    public double hotKeyShare;
    /** Salt the hot key over this many sub-keys (1 for no salting). */
    public int salt = 1;

    /** One-way network delay. */
    public long netMicros = 250;
    /** Extra random delay, 0 to this (per connection order is kept, as TCP does). */
    public long netJitterMicros = 100;
    /** Broker CPU per produce request. */
    public long brokerRequestMicros = 150;
    /** Broker CPU per fetch request (follower). */
    public long brokerFetchMicros = 100;
    /** Broker CPU per KB moved (append or replicate). */
    public double brokerMicrosPerKb = 20;

    /** Consumers in the group at the start. */
    public int consumers = 6;
    /** Rebalance protocol. */
    public GroupCoordinator.Protocol protocol = GroupCoordinator.Protocol.COOPERATIVE;
    /** Assignor. */
    public String assignor = "cooperative-sticky";
    /** Processing time per record. */
    public long processingMicros = 150;
    /** max.poll.records. */
    public int maxPollRecords = 500;
    /** Delay before polling again after an empty fetch. */
    public long idlePollMicros = 1_000;
    /** heartbeat.interval.ms. */
    public long heartbeatMicros = 250_000;
    /** session.timeout.ms. */
    public long sessionTimeoutMicros = 1_000_000;
    /** max.poll.interval.ms (rebalance timeout). */
    public long rebalanceTimeoutMicros = 5_000_000;
    /** Commit offsets before processing a poll (at most once) instead of after (at least once). */
    public boolean commitBeforeProcessing;

    /** Scripted crashes and restarts. */
    public List<Fault> faults = new ArrayList<>();
    /** How often lag is sampled. */
    public long sampleMicros = 100_000;

    /** @return the assignor */
    public Assignor assignorInstance() {
        return Assignor.named(assignor);
    }

    /** @return a field-by-field copy (the fault list is copied too) */
    public Settings copy() {
        Settings c = new Settings();
        c.name = name;
        c.seed = seed;
        c.brokers = brokers;
        c.partitions = partitions;
        c.replicationFactor = replicationFactor;
        c.minIsr = minIsr;
        c.uncleanElection = uncleanElection;
        c.replicaLagMaxMicros = replicaLagMaxMicros;
        c.detectMicros = detectMicros;
        c.replicaFetchWaitMicros = replicaFetchWaitMicros;
        c.producers = producers;
        c.producer = producer;
        c.ratePerSec = ratePerSec;
        c.durationMicros = durationMicros;
        c.drainMicros = drainMicros;
        c.keys = keys;
        c.zipf = zipf;
        c.hotKeyShare = hotKeyShare;
        c.salt = salt;
        c.netMicros = netMicros;
        c.netJitterMicros = netJitterMicros;
        c.brokerRequestMicros = brokerRequestMicros;
        c.brokerFetchMicros = brokerFetchMicros;
        c.brokerMicrosPerKb = brokerMicrosPerKb;
        c.consumers = consumers;
        c.protocol = protocol;
        c.assignor = assignor;
        c.processingMicros = processingMicros;
        c.maxPollRecords = maxPollRecords;
        c.idlePollMicros = idlePollMicros;
        c.heartbeatMicros = heartbeatMicros;
        c.sessionTimeoutMicros = sessionTimeoutMicros;
        c.rebalanceTimeoutMicros = rebalanceTimeoutMicros;
        c.commitBeforeProcessing = commitBeforeProcessing;
        c.faults = new ArrayList<>(faults);
        c.sampleMicros = sampleMicros;
        return c;
    }
}
