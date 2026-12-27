package com.tutorials.kafka.broker;

import com.tutorials.kafka.core.TopicPartition;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The controller's and the leader's view of one partition: replica list, leader and its
 * epoch, the in-sync replica set (ISR), the high watermark (HW), what the leader knows of
 * each follower, and the state of idempotent producers.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionState {

    /** One contiguous run of sequence numbers of one producer, written at baseOffset. */
    record SeqRun(int firstSeq, int lastSeq, long baseOffset) {
    }

    final TopicPartition tp;
    final List<Integer> replicas;
    final int minIsr;
    int leader;
    int leaderEpoch;
    final TreeSet<Integer> isr = new TreeSet<>();
    long highWatermark;
    /** Follower id to the log end offset it last reported (the leader's view). */
    final Map<Integer, Long> followerLeo = new HashMap<>();
    /** Follower id to the last time it was caught up with the leader. */
    final Map<Integer, Long> lastCaughtUp = new HashMap<>();
    final Map<Integer, Long> lastFetchTime = new HashMap<>();
    final Map<Integer, Long> lastFetchLeaderLeo = new HashMap<>();
    /** The leader's log end offset when it was elected: a follower must have copied up to there. */
    long leaderStartOffset;
    /** Producer id to its last few runs of sequence numbers. */
    final Map<Long, ArrayDeque<SeqRun>> producers = new HashMap<>();

    PartitionState(TopicPartition tp, List<Integer> replicas, int minIsr) {
        this.tp = tp;
        this.replicas = List.copyOf(replicas);
        this.minIsr = minIsr;
        this.leader = replicas.get(0);
        this.isr.addAll(replicas);
    }

    /** @return the partition */
    public TopicPartition tp() {
        return tp;
    }

    /** @return broker ids holding a replica, preferred leader first */
    public List<Integer> replicas() {
        return replicas;
    }

    /** @return leader broker id, or -1 when the partition is offline */
    public int leader() {
        return leader;
    }

    /** @return leader epoch, incremented on every election */
    public int leaderEpoch() {
        return leaderEpoch;
    }

    /** @return the in-sync replicas, sorted */
    public List<Integer> isr() {
        return Collections.unmodifiableList(new ArrayList<>(isr));
    }

    /** @return the high watermark: consumers read below it, acks=all waits for it */
    public long highWatermark() {
        return highWatermark;
    }

    /** @return min.insync.replicas */
    public int minIsr() {
        return minIsr;
    }
}
