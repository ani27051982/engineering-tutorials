package com.tutorials.kafka.consumer;

import com.tutorials.kafka.core.TopicPartition;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The broker side of one consumer group: membership, heartbeats, rebalance rounds, the
 * assignment, and committed offsets.
 *
 * <p>A rebalance round starts when a member joins, leaves or misses its session timeout.
 * Every member learns of it from its next heartbeat and rejoins, reporting what it owns;
 * when all have rejoined (or the rebalance timeout drops the stragglers), the assignor runs,
 * the generation goes up and every member gets its partitions.
 *
 * <ul>
 *   <li><b>Eager</b> (stop the world): members give up all partitions before rejoining, so the
 *       whole group stops consuming from the first heartbeat that says "rebalance" until
 *       the new assignment arrives.</li>
 *   <li><b>Cooperative</b> (incremental): members keep consuming while they rejoin. A partition
 *       that moves is first only taken away (round 1); its owner revokes it and rejoins,
 *       which starts round 2, in which it is given to its new owner. Only moving
 *       partitions pause.</li>
 * </ul>
 * Commits from a member the coordinator no longer knows (expired, a zombie) or for a
 * partition it does not own are refused, so a dead consumer cannot overwrite the new
 * owner's progress.
 *
 * @author Animesh Kumar Dubey
 */
public final class GroupCoordinator {

    /** Finished rounds kept for {@link #history}: a group that rebalances for months must not grow. */
    private static final int HISTORY = 100;

    /** Rebalance protocol. */
    public enum Protocol {
        /** Revoke everything, then reassign. */
        EAGER,
        /** Revoke only what moves, in a second round. */
        COOPERATIVE;

        /**
         * @param s {@code eager} or {@code cooperative}
         * @return the protocol
         */
        public static Protocol parse(String s) {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        }
    }

    /** Answer to a heartbeat. */
    public enum Heartbeat {
        /** Carry on. */
        OK,
        /** A round is in progress and this member has not rejoined: rejoin. */
        REBALANCE_IN_PROGRESS,
        /** The coordinator dropped this member (session expired): rejoin as new. */
        UNKNOWN_MEMBER
    }

    /**
     * A finished round.
     *
     * @param generation  new generation
     * @param assignments member to its partitions
     * @param moved       eager: partitions that went to another member than before; cooperative:
     *                    partitions withheld this round, until their owner gives them up
     * @param members     group size
     */
    public record Round(int generation, Map<String, List<TopicPartition>> assignments, int moved, int members) {
    }

    private static final class Member {
        final String id;
        long lastHeartbeat;
        boolean joined;
        List<TopicPartition> owned = List.of();
        List<TopicPartition> assignment = List.of();

        Member(String id, long now) {
            this.id = id;
            this.lastHeartbeat = now;
        }
    }

    private final String group;
    private final Assignor assignor;
    private final Protocol protocol;
    private final long sessionTimeoutMicros;
    private final long rebalanceTimeoutMicros;
    private final Supplier<List<TopicPartition>> partitions;
    private final OffsetStore offsets;
    private final Map<String, Member> members = new TreeMap<>();
    private Consumer<Round> roundListener = r -> { };
    private Consumer<Map<String, Object>> events = e -> { };
    private boolean rebalancing;
    private long roundStartedMicros;
    private long initialDelayMicros;
    private long notBeforeMicros;
    private int generation;
    private long rounds;
    private long partitionsMoved;
    private long expired;
    private long refusedCommits;
    private final Map<TopicPartition, String> lastOwner = new HashMap<>();
    private final ArrayDeque<Round> history = new ArrayDeque<>();

    /**
     * @param group                  group id
     * @param assignor               assignor
     * @param protocol               eager or cooperative
     * @param sessionTimeoutMicros   {@code session.timeout.ms}
     * @param rebalanceTimeoutMicros {@code max.poll.interval.ms}: how long a round waits for rejoins
     * @param partitions             the subscribed topic's partitions (read at each round, so
     *                               added partitions are picked up)
     * @param offsets                where commits go
     */
    public GroupCoordinator(String group, Assignor assignor, Protocol protocol, long sessionTimeoutMicros,
                            long rebalanceTimeoutMicros, Supplier<List<TopicPartition>> partitions,
                            OffsetStore offsets) {
        this.group = group;
        this.assignor = assignor;
        this.protocol = protocol;
        this.sessionTimeoutMicros = sessionTimeoutMicros;
        this.rebalanceTimeoutMicros = rebalanceTimeoutMicros;
        this.partitions = partitions;
        this.offsets = offsets;
    }

    /**
     * {@code group.initial.rebalance.delay.ms}: when the first member joins an empty group,
     * wait this long for the others before assigning, instead of rebalancing once per
     * arriving member. Completed by {@link #expire} after the delay.
     *
     * @param micros the delay
     */
    public void initialRebalanceDelay(long micros) {
        this.initialDelayMicros = micros;
    }

    /** @param listener called when a round completes (the join responses) */
    public void onRound(Consumer<Round> listener) {
        this.roundListener = listener;
    }

    /** @param listener receives one map per group event */
    public void onEvent(Consumer<Map<String, Object>> listener) {
        this.events = listener;
    }

    private void event(String msg, Object... kv) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("msg", msg);
        e.put("group", group);
        for (int i = 0; i < kv.length; i += 2) {
            e.put((String) kv[i], kv[i + 1]);
        }
        events.accept(e);
    }

    /**
     * A member (re)joins, reporting what it owns now (empty under eager, which revokes first).
     *
     * @param memberId member id
     * @param owned    partitions it still owns
     * @param now      current time
     * @return the round that completed because of this join, or null if the round still waits
     */
    public Round join(String memberId, List<TopicPartition> owned, long now) {
        Member m = members.get(memberId);
        if (m == null) {
            if (members.isEmpty() && rounds == 0) {
                notBeforeMicros = now + initialDelayMicros;
            }
            m = new Member(memberId, now);
            members.put(memberId, m);
            event("member joined", "member", memberId);
            startRound(now, "member joined");
        } else if (!rebalancing) {
            startRound(now, "member rejoined");
        }
        m.lastHeartbeat = now;
        m.joined = true;
        m.owned = List.copyOf(owned);
        return maybeComplete(now);
    }

    /**
     * @param memberId member id
     * @param now      current time
     * @return what the member should do
     */
    public Heartbeat heartbeat(String memberId, long now) {
        Member m = members.get(memberId);
        if (m == null) {
            return Heartbeat.UNKNOWN_MEMBER;
        }
        m.lastHeartbeat = now;
        return rebalancing && !m.joined ? Heartbeat.REBALANCE_IN_PROGRESS : Heartbeat.OK;
    }

    /**
     * A member leaves on purpose (clean shutdown).
     *
     * @param memberId member id
     * @param now      current time
     * @return the round that completed, or null
     */
    public Round leave(String memberId, long now) {
        if (members.remove(memberId) == null) {
            return null;
        }
        event("member left", "member", memberId);
        if (members.isEmpty()) {
            rebalancing = false;
            return null;
        }
        startRound(now, "member left");
        return maybeComplete(now);
    }

    /**
     * Drops members whose last heartbeat is older than the session timeout, and members that
     * did not rejoin a round within the rebalance timeout.
     *
     * @param now current time
     * @return the round that completed, or null
     */
    public Round expire(long now) {
        List<String> gone = new ArrayList<>();
        for (Member m : members.values()) {
            if (now - m.lastHeartbeat > sessionTimeoutMicros
                    || (rebalancing && !m.joined && now - roundStartedMicros > rebalanceTimeoutMicros)) {
                gone.add(m.id);
            }
        }
        if (gone.isEmpty()) {
            return maybeComplete(now);
        }
        for (String id : gone) {
            members.remove(id);
            expired++;
            event("member expired", "member", id);
        }
        if (members.isEmpty()) {
            rebalancing = false;
            return null;
        }
        if (!rebalancing) {
            startRound(now, "session expired");
        }
        return maybeComplete(now);
    }

    private void startRound(long now, String reason) {
        if (!rebalancing) {
            rebalancing = true;
            roundStartedMicros = now;
            for (Member m : members.values()) {
                m.joined = false;
            }
            event("rebalance started", "reason", reason, "generation", generation);
        }
    }

    private Round maybeComplete(long now) {
        if (!rebalancing || now < notBeforeMicros) {
            return null;
        }
        for (Member m : members.values()) {
            if (!m.joined) {
                return null;
            }
        }
        List<String> ids = new ArrayList<>(members.keySet());
        Map<String, List<TopicPartition>> owned = new TreeMap<>();
        Map<TopicPartition, String> ownerOf = new TreeMap<>();
        for (Member m : members.values()) {
            owned.put(m.id, m.owned);
            for (TopicPartition tp : m.owned) {
                ownerOf.putIfAbsent(tp, m.id);
            }
        }
        Map<String, List<TopicPartition>> target = assignor.assign(ids, partitions.get(), owned);
        Map<String, List<TopicPartition>> result = new TreeMap<>();
        int moved = 0;
        for (String id : ids) {
            List<TopicPartition> give = new ArrayList<>();
            for (TopicPartition tp : target.get(id)) {
                String owner = ownerOf.get(tp);
                if (protocol == Protocol.COOPERATIVE && owner != null && !owner.equals(id)) {
                    moved++; // withheld until its owner revokes it
                    continue;
                }
                String before = lastOwner.put(tp, id);
                if (before != null && !before.equals(id)) {
                    partitionsMoved++;
                    moved += protocol == Protocol.EAGER ? 1 : 0;
                }
                give.add(tp);
            }
            result.put(id, give);
        }
        generation++;
        rounds++;
        rebalancing = false;
        for (Member m : members.values()) {
            m.assignment = List.copyOf(result.get(m.id));
            if (protocol == Protocol.EAGER) {
                m.owned = m.assignment; // it gave up the rest before joining, so it may not commit it
            }
            m.joined = false;
        }
        Round r = new Round(generation, result, moved, members.size());
        history.addLast(r);
        if (history.size() > HISTORY) {
            history.pollFirst();
        }
        event("rebalance completed", "generation", generation, "members", members.size(), "moved", moved,
                "pauseMs", (now - roundStartedMicros) / 1000.0);
        roundListener.accept(r);
        return r;
    }

    /**
     * Commits offsets for a member.
     *
     * @param memberId member id
     * @param commits  partition to the next offset to read
     * @param now      current time
     * @return false (and nothing stored) if the member is unknown or does not own a partition
     */
    public boolean commit(String memberId, Map<TopicPartition, Long> commits, long now) {
        Member m = members.get(memberId);
        if (m == null) {
            refusedCommits++;
            return false;
        }
        Set<TopicPartition> mine = new HashSet<>(m.assignment);
        mine.addAll(m.owned);
        for (TopicPartition tp : commits.keySet()) {
            if (!mine.contains(tp)) {
                refusedCommits++;
                return false;
            }
        }
        for (Map.Entry<TopicPartition, Long> e : commits.entrySet()) {
            offsets.commit(group, e.getKey(), e.getValue(), now);
        }
        return true;
    }

    /**
     * Commits without membership checks (a standalone consumer, or an admin reset).
     *
     * @param tp     partition
     * @param offset next offset to read
     * @param now    current time
     */
    public void commitUnchecked(TopicPartition tp, long offset, long now) {
        offsets.commit(group, tp, offset, now);
    }

    /**
     * @param tp partition
     * @return committed offset, or -1
     */
    public long committed(TopicPartition tp) {
        return offsets.committed(group, tp);
    }

    /**
     * After a member processed its assignment it adopts it; under cooperative it reports the
     * partitions it revoked by rejoining, which this method does not do for it.
     *
     * @param memberId member id
     * @param owned    what it owns now
     */
    public void owned(String memberId, List<TopicPartition> owned) {
        Member m = members.get(memberId);
        if (m != null) {
            m.owned = List.copyOf(owned);
        }
    }

    /**
     * @param memberId member id
     * @return its latest assignment (empty for an unknown member)
     */
    public List<TopicPartition> assignment(String memberId) {
        Member m = members.get(memberId);
        return m == null ? List.of() : m.assignment;
    }

    /** @return member ids */
    public List<String> members() {
        return new ArrayList<>(members.keySet());
    }

    /**
     * @param memberId member id
     * @return true if known
     */
    public boolean isMember(String memberId) {
        return members.containsKey(memberId);
    }

    /** @return true while a round waits for rejoins */
    public boolean rebalancing() {
        return rebalancing;
    }

    /** @return when the current round started */
    public long roundStartedMicros() {
        return roundStartedMicros;
    }

    /** @return current generation */
    public int generation() {
        return generation;
    }

    /** @return completed rounds */
    public long rounds() {
        return rounds;
    }

    /** @return partitions given to another member than their last owner, over all rounds */
    public long partitionsMoved() {
        return partitionsMoved;
    }

    /** @return members dropped by a timeout */
    public long expiredMembers() {
        return expired;
    }

    /** @return refused commits */
    public long refusedCommits() {
        return refusedCommits;
    }

    /** @return the latest completed rounds (at most 100), oldest first */
    public List<Round> history() {
        return List.copyOf(history);
    }

    /** @return group id */
    public String group() {
        return group;
    }

    /** @return the protocol */
    public Protocol protocol() {
        return protocol;
    }

    /** @return the assignor */
    public Assignor assignor() {
        return assignor;
    }

    /** @return session timeout */
    public long sessionTimeoutMicros() {
        return sessionTimeoutMicros;
    }
}
