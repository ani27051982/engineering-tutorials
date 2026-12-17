package com.tutorials.messagequeue.replication;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One broker's copy of one partition: the entries, its high watermark, the leader
 * epoch cache and the idempotent producers' state.
 *
 * <p>The <b>leader epoch cache</b> maps each leader epoch to the first offset written in
 * it. After a failover a follower asks the new leader "where does my latest epoch end
 * in your log?" and truncates there, which removes exactly the records the old leader
 * wrote but never replicated (Kafka's KIP-101). Truncating to the high watermark instead
 * can lose committed data or keep divergent data, which is why Kafka moved away from it.
 *
 * <p>The <b>producer state</b> keeps, per producer id, its epoch and the last five
 * batches (first and last sequence, first offset), so a retried batch is recognised as a
 * duplicate. It is rebuilt from the entries, so a follower that becomes leader dedupes
 * retries just as the old leader would have.
 *
 * @author Animesh Kumar Dubey
 */
public final class ReplicaLog {

    /** How many recent batches per producer are remembered for deduplication (Kafka uses 5). */
    static final int BATCHES_REMEMBERED = 5;

    /** Result of an epoch lookup. */
    record EpochEnd(int epoch, long endOffset) {
    }

    /** Verdict on an incoming idempotent batch. */
    enum SequenceCheck { APPEND, DUPLICATE, OUT_OF_ORDER, FENCED }

    private record BatchMeta(int firstSeq, int lastSeq, long firstOffset) {
    }

    private static final class ProducerState {
        short epoch;
        int lastSeq = -1;
        final Deque<BatchMeta> batches = new ArrayDeque<>();
    }

    private final int brokerId;
    private final List<LogEntry> entries = new ArrayList<>();
    private final TreeMap<Integer, Long> epochStart = new TreeMap<>();
    private final Map<Long, ProducerState> producers = new HashMap<>();
    private long highWatermark;
    private long duplicateCheckOffset = -1;

    ReplicaLog(int brokerId) {
        this.brokerId = brokerId;
    }

    /** @return the broker holding this copy */
    public int brokerId() {
        return brokerId;
    }

    /** @return offset the next entry will get */
    public long logEndOffset() {
        return entries.size();
    }

    /** @return entries below this offset are committed (on every in-sync replica) */
    public long highWatermark() {
        return highWatermark;
    }

    void highWatermark(long hw) {
        this.highWatermark = hw;
    }

    /** @return all entries, read-only */
    public List<LogEntry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** @return epoch to start offset, read-only */
    public Map<Integer, Long> epochStartOffsets() {
        return Collections.unmodifiableMap(epochStart);
    }

    /** @return the values in offset order (handy in tests) */
    public List<String> values() {
        return entries.stream().map(LogEntry::value).toList();
    }

    List<LogEntry> read(long from, long toExclusive, int max) {
        long end = Math.min(Math.min(toExclusive, entries.size()), from + max);
        return from >= end ? List.of() : List.copyOf(entries.subList((int) from, (int) end));
    }

    void append(LogEntry e) {
        if (e.offset() != entries.size()) {
            throw new IllegalStateException("broker " + brokerId + " expected offset " + entries.size()
                    + " but got " + e.offset());
        }
        entries.add(e);
        if (epochStart.isEmpty() || epochStart.lastKey() < e.leaderEpoch()) {
            epochStart.put(e.leaderEpoch(), e.offset());
        }
        track(e);
    }

    /** @return the epoch of the newest entry, or -1 when empty */
    int latestEpoch() {
        return epochStart.isEmpty() ? -1 : epochStart.lastKey();
    }

    /**
     * Kafka's {@code OffsetsForLeaderEpoch}: the largest epoch at or below {@code epoch}
     * that this log knows, and the offset where it ends (the start of the next epoch, or
     * the log end).
     */
    EpochEnd endOffsetFor(int epoch) {
        Map.Entry<Integer, Long> floor = epochStart.floorEntry(epoch);
        Map.Entry<Integer, Long> next = epochStart.higherEntry(epoch);
        return new EpochEnd(floor == null ? -1 : floor.getKey(), next == null ? entries.size() : next.getValue());
    }

    /** Removes every entry at or after {@code offset} and rebuilds the derived state. */
    void truncateTo(long offset) {
        if (offset >= entries.size()) {
            return;
        }
        entries.subList((int) offset, entries.size()).clear();
        epochStart.values().removeIf(start -> start >= offset);
        highWatermark = Math.min(highWatermark, offset);
        producers.clear();
        entries.forEach(this::track);
    }

    /** The broker's disk was lost: an empty replica that must copy everything again. */
    void clear() {
        truncateTo(0);
    }

    /**
     * Decides what to do with an idempotent batch.
     *
     * @return the verdict; for {@code DUPLICATE}, {@link #duplicateOffset()} gives the original offset
     */
    SequenceCheck check(long producerId, short producerEpoch, int baseSeq, int count) {
        ProducerState s = producers.get(producerId);
        if (s == null) {
            return baseSeq == 0 ? SequenceCheck.APPEND : SequenceCheck.OUT_OF_ORDER;
        }
        if (producerEpoch < s.epoch) {
            return SequenceCheck.FENCED;
        }
        if (producerEpoch > s.epoch) {
            return baseSeq == 0 ? SequenceCheck.APPEND : SequenceCheck.OUT_OF_ORDER;
        }
        for (BatchMeta b : s.batches) {
            if (b.firstSeq() == baseSeq && b.lastSeq() == baseSeq + count - 1) {
                duplicateCheckOffset = b.firstOffset();
                return SequenceCheck.DUPLICATE;
            }
        }
        return baseSeq == s.lastSeq + 1 ? SequenceCheck.APPEND : SequenceCheck.OUT_OF_ORDER;
    }

    /** @return the original first offset of the batch last reported as a duplicate */
    long duplicateOffset() {
        return duplicateCheckOffset;
    }

    private void track(LogEntry e) {
        if (e.producerId() < 0) {
            return;
        }
        ProducerState s = producers.computeIfAbsent(e.producerId(), id -> new ProducerState());
        if (e.producerEpoch() != s.epoch) {
            s.epoch = e.producerEpoch();
            s.batches.clear();
        }
        if (e.sequence() == e.batchBaseSequence() || s.batches.isEmpty()) {
            s.batches.addLast(new BatchMeta(e.sequence(), e.sequence(), e.offset()));
            if (s.batches.size() > BATCHES_REMEMBERED) {
                s.batches.removeFirst();
            }
        } else {
            BatchMeta last = s.batches.removeLast();
            s.batches.addLast(new BatchMeta(last.firstSeq(), e.sequence(), last.firstOffset()));
        }
        s.lastSeq = e.sequence();
    }
}
