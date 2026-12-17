package com.tutorials.messagequeue.group;

import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.Topic;
import com.tutorials.messagequeue.log.TopicPartition;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * A consumer group and its coordinator (examples 2 and 3): membership, partition
 * assignment, rebalancing, fetch positions and committed offsets.
 *
 * <p>How at-least-once delivery falls out of it:
 * <ul>
 *   <li>{@link #poll} advances a <em>position</em> per partition; nothing is durable yet;</li>
 *   <li>{@link #commit} stores the position as the <em>committed offset</em> (the next
 *       offset to read, Kafka's convention);</li>
 *   <li>when a partition changes owner (a member joins, leaves or stops heartbeating), the
 *       new owner starts at the committed offset, so records polled but not committed by
 *       the old owner are delivered again. Processing must therefore be idempotent.</li>
 * </ul>
 *
 * <p>Every rebalance bumps the <em>generation</em>. Polls and commits must quote the
 * current one, which fences off a "zombie" member that was expired while paused and
 * would otherwise commit offsets for partitions it no longer owns.
 *
 * <p>Rebalancing is synchronous and done by the coordinator (Kafka runs the assignor on
 * a group leader and has members rejoin); the observable result is the same. All
 * public methods are synchronized: the group is the unit of coordination.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConsumerGroup {

    private final String groupId;
    private final List<String> topics;
    private final Assignor assignor;
    private final Function<String, Topic> topicLookup;
    private final Clock clock;
    private final Duration sessionTimeout;
    private final OffsetReset reset;

    private final Map<String, Long> lastSeen = new TreeMap<>();
    private Map<String, List<TopicPartition>> assignment = new TreeMap<>();
    private final Map<TopicPartition, String> owners = new HashMap<>();
    private final Map<TopicPartition, Long> positions = new HashMap<>();
    private final Map<TopicPartition, Long> committed = new TreeMap<>();
    private int generation;
    private int offsetResets;

    /**
     * Creates an empty group.
     *
     * @param groupId        group name
     * @param topics         topics every member subscribes to
     * @param assignor       assignment strategy
     * @param topicLookup    finds a topic by name (the broker)
     * @param clock          injected clock for session timeouts
     * @param sessionTimeout a member silent for longer than this is removed
     * @param reset          where to start without a usable committed offset
     */
    public ConsumerGroup(String groupId, List<String> topics, Assignor assignor, Function<String, Topic> topicLookup,
                         Clock clock, Duration sessionTimeout, OffsetReset reset) {
        if (topics.isEmpty()) {
            throw new IllegalArgumentException("a group must subscribe to at least one topic");
        }
        this.groupId = groupId;
        this.topics = List.copyOf(topics);
        this.assignor = assignor;
        this.topicLookup = topicLookup;
        this.clock = clock;
        this.sessionTimeout = sessionTimeout;
        this.reset = reset;
        this.topics.forEach(topicLookup::apply); // fail fast on an unknown topic
    }

    /**
     * Adds a member (or refreshes an existing one) and returns its assignment. A new
     * member triggers a rebalance.
     *
     * @param memberId member id
     * @return the member's partitions in the (possibly new) generation
     */
    public synchronized MemberAssignment join(String memberId) {
        if (memberId == null || memberId.isBlank()) {
            throw new IllegalArgumentException("memberId is required");
        }
        expireMembers();
        boolean isNew = !lastSeen.containsKey(memberId);
        lastSeen.put(memberId, now());
        if (isNew) {
            rebalance();
        }
        return assignmentOf(memberId);
    }

    /**
     * Removes a member on purpose (graceful shutdown). Its partitions move to the others,
     * starting at the committed offsets, so a careful consumer commits before leaving.
     *
     * @param memberId member id
     */
    public synchronized void leave(String memberId) {
        requireMember(memberId);
        lastSeen.remove(memberId);
        rebalance();
    }

    /**
     * Removes members that have not been heard from within the session timeout (a crash
     * or a long pause looks the same from here) and rebalances if any were removed.
     *
     * @return the expired member ids
     */
    public synchronized List<String> expireMembers() {
        long cutoff = now() - sessionTimeout.toMillis();
        List<String> dead = lastSeen.entrySet().stream().filter(e -> e.getValue() < cutoff).map(Map.Entry::getKey).toList();
        if (!dead.isEmpty()) {
            dead.forEach(lastSeen::remove);
            rebalance();
        }
        return dead;
    }

    /**
     * Keeps a member alive and tells it whether it must pick up a new assignment.
     *
     * @param memberId   member id
     * @param generation generation the member believes is current
     * @throws IllegalGenerationException if the group rebalanced since
     */
    public synchronized void heartbeat(String memberId, int generation) {
        touch(memberId, generation);
    }

    /**
     * The member's current assignment (also a heartbeat). A member calls this after an
     * {@link IllegalGenerationException}.
     *
     * @param memberId member id
     * @return its partitions and the current generation
     */
    public synchronized MemberAssignment assignment(String memberId) {
        expireMembers();
        requireMember(memberId);
        lastSeen.put(memberId, now());
        return assignmentOf(memberId);
    }

    /**
     * Fetches up to {@code max} records from the member's partitions, in partition order,
     * and advances the positions past them. Nothing is committed.
     *
     * @param memberId   member id
     * @param generation current generation, as returned by join or assignment
     * @param max        maximum records to return
     * @return the records
     */
    public synchronized List<Delivery> poll(String memberId, int generation, int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be >= 1");
        }
        touch(memberId, generation);
        List<Delivery> out = new ArrayList<>();
        for (TopicPartition tp : assignment.getOrDefault(memberId, List.of())) {
            if (out.size() >= max) {
                break;
            }
            PartitionLog log = log(tp);
            long position = position(tp, log);
            for (Record r : log.read(position, max - out.size())) {
                out.add(new Delivery(tp, r));
                position = r.offset() + 1;
            }
            positions.put(tp, position);
        }
        return out;
    }

    /**
     * Commits the member's current positions for all its partitions.
     *
     * @param memberId   member id
     * @param generation current generation
     * @return the offsets committed
     */
    public synchronized Map<TopicPartition, Long> commit(String memberId, int generation) {
        touch(memberId, generation);
        Map<TopicPartition, Long> offsets = new LinkedHashMap<>();
        for (TopicPartition tp : assignment.getOrDefault(memberId, List.of())) {
            Long position = positions.get(tp);
            if (position != null) {
                offsets.put(tp, position);
            }
        }
        committed.putAll(offsets);
        return offsets;
    }

    /**
     * Commits explicit offsets (the next offset to read) for some of the member's
     * partitions, for consumers that commit after each processed record.
     *
     * @param memberId   member id
     * @param generation current generation
     * @param offsets    partition to next offset to read
     */
    public synchronized void commit(String memberId, int generation, Map<TopicPartition, Long> offsets) {
        touch(memberId, generation);
        for (Map.Entry<TopicPartition, Long> e : offsets.entrySet()) {
            TopicPartition tp = e.getKey();
            if (!memberId.equals(owners.get(tp))) {
                throw new IllegalArgumentException(memberId + " does not own " + tp);
            }
            PartitionLog log = log(tp);
            if (e.getValue() < 0 || e.getValue() > log.logEndOffset()) {
                throw new IllegalArgumentException("offset " + e.getValue() + " is beyond the end of " + tp);
            }
        }
        committed.putAll(offsets);
    }

    /**
     * @param tp a partition
     * @return its committed offset, if any
     */
    public synchronized OptionalLong committed(TopicPartition tp) {
        Long c = committed.get(tp);
        return c == null ? OptionalLong.empty() : OptionalLong.of(c);
    }

    /** @return every committed offset, sorted by partition */
    public synchronized Map<TopicPartition, Long> committedOffsets() {
        return Collections.unmodifiableMap(new TreeMap<>(committed));
    }

    /**
     * Records not yet committed: log end offset minus committed offset (or minus the
     * log start offset when nothing is committed). The usual alert for a stuck consumer.
     *
     * @param tp a partition of a subscribed topic
     * @return the lag in records
     */
    public synchronized long lag(TopicPartition tp) {
        PartitionLog log = log(tp);
        long from = Math.max(committed.getOrDefault(tp, log.logStartOffset()), log.logStartOffset());
        return log.logEndOffset() - from;
    }

    /** @return group name */
    public String groupId() {
        return groupId;
    }

    /** @return subscribed topics */
    public List<String> topics() {
        return topics;
    }

    /** @return the assignor's name */
    public String assignorName() {
        return assignor.name();
    }

    /** @return current generation (0 before anyone joined) */
    public synchronized int generation() {
        return generation;
    }

    /** @return live member ids, sorted */
    public synchronized List<String> members() {
        return List.copyOf(lastSeen.keySet());
    }

    /** @return member id to partitions for the current generation */
    public synchronized Map<String, List<TopicPartition>> currentAssignment() {
        return Collections.unmodifiableMap(new TreeMap<>(assignment));
    }

    /** @return how many times a position was reset by the {@link OffsetReset} policy */
    public synchronized int offsetResets() {
        return offsetResets;
    }

    private void rebalance() {
        Map<String, Integer> partitionsPerTopic = new TreeMap<>();
        for (String t : topics) {
            partitionsPerTopic.put(t, topicLookup.apply(t).partitionCount());
        }
        Map<String, List<TopicPartition>> next = assignor.assign(List.copyOf(lastSeen.keySet()), partitionsPerTopic);
        Map<TopicPartition, String> nextOwners = new HashMap<>();
        next.forEach((member, tps) -> tps.forEach(tp -> nextOwners.put(tp, member)));
        // A partition that changes hands restarts at its committed offset: the new owner
        // cannot know how far the old one got. This is where redelivery comes from.
        for (Map.Entry<TopicPartition, String> e : nextOwners.entrySet()) {
            if (!e.getValue().equals(owners.get(e.getKey()))) {
                positions.remove(e.getKey());
            }
        }
        positions.keySet().removeIf(tp -> !nextOwners.containsKey(tp));
        owners.clear();
        owners.putAll(nextOwners);
        assignment = new TreeMap<>(next);
        generation++;
    }

    private long position(TopicPartition tp, PartitionLog log) {
        Long position = positions.get(tp);
        if (position == null) {
            position = committed.get(tp);
        }
        if (position == null || position < log.logStartOffset() || position > log.logEndOffset()) {
            // No committed offset, or retention deleted it: apply the reset policy rather
            // than failing every poll forever (see BugRegressionTest).
            if (position != null) {
                offsetResets++;
            }
            position = reset == OffsetReset.EARLIEST ? log.logStartOffset() : log.logEndOffset();
        }
        positions.put(tp, position);
        return position;
    }

    private void touch(String memberId, int quoted) {
        expireMembers();
        requireMember(memberId);
        if (quoted != generation) {
            throw new IllegalGenerationException(memberId, quoted, generation);
        }
        lastSeen.put(memberId, now());
    }

    private void requireMember(String memberId) {
        if (!lastSeen.containsKey(memberId)) {
            throw new UnknownMemberException(groupId, memberId);
        }
    }

    private MemberAssignment assignmentOf(String memberId) {
        return new MemberAssignment(memberId, generation, List.copyOf(assignment.getOrDefault(memberId, List.of())));
    }

    private PartitionLog log(TopicPartition tp) {
        if (!topics.contains(tp.topic())) {
            throw new IllegalArgumentException(groupId + " does not subscribe to " + tp.topic());
        }
        return topicLookup.apply(tp.topic()).partition(tp.partition());
    }

    private long now() {
        return clock.millis();
    }
}
