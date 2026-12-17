package com.tutorials.messagequeue.log;

import java.util.ArrayList;
import java.util.List;

/**
 * One partition: an append-only, segmented log addressed by offset (example 1),
 * with retention by size and by age (example 4).
 *
 * <p>Invariants:
 * <ul>
 *   <li>offsets are assigned in append order and never reused, even after deletion;</li>
 *   <li>{@code logStartOffset <= logEndOffset}; records in between are readable;</li>
 *   <li>retention deletes whole segments from the old end and never the active one.</li>
 * </ul>
 * All methods are synchronized: a partition has a single writer (its leader) and the
 * lock keeps readers from seeing a half-rolled segment.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionLog {

    private final TopicPartition id;
    private final RetentionPolicy policy;
    private final List<LogSegment> segments = new ArrayList<>();
    private long logStartOffset;
    private long logEndOffset;
    private long bytes;

    /**
     * Creates an empty partition.
     *
     * @param id     which partition this is
     * @param policy segment size and retention limits
     */
    public PartitionLog(TopicPartition id, RetentionPolicy policy) {
        this.id = id;
        this.policy = policy;
        segments.add(new LogSegment(0));
    }

    /**
     * Appends a record and returns its offset.
     *
     * @param key       optional key
     * @param value     payload
     * @param timestamp append time in epoch milliseconds
     * @return the record as stored, with its offset
     */
    public synchronized Record append(String key, String value, long timestamp) {
        if (value == null) {
            throw new IllegalArgumentException("value is required");
        }
        LogSegment active = segments.getLast();
        // Roll before the active segment would overflow, but never leave a segment empty:
        // a record larger than segmentBytes still needs a home.
        if (active.size() > 0 && active.bytes() + Record.sizeOf(key, value) > policy.segmentBytes()) {
            active = new LogSegment(logEndOffset);
            segments.add(active);
        }
        Record record = new Record(logEndOffset, timestamp, key, value);
        active.add(record);
        logEndOffset++;
        bytes += record.sizeBytes();
        return record;
    }

    /**
     * Reads up to {@code max} records starting at {@code offset}.
     *
     * @param offset first offset to return; {@code logEndOffset} returns an empty list
     *               (a consumer that is caught up simply gets nothing)
     * @param max    maximum number of records, at least 1
     * @return the records in offset order
     * @throws OffsetOutOfRangeException if the offset was deleted or is in the future
     */
    public synchronized List<Record> read(long offset, int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be >= 1");
        }
        if (offset < logStartOffset || offset > logEndOffset) {
            throw new OffsetOutOfRangeException(offset, logStartOffset, logEndOffset);
        }
        List<Record> out = new ArrayList<>();
        int s = segmentIndexFor(offset);
        for (long o = offset; o < logEndOffset && out.size() < max; o++) {
            while (o >= segments.get(s).nextOffset()) {
                s++;
            }
            out.add(segments.get(s).get(o));
        }
        return out;
    }

    /** Binary search for the segment whose base offset is the greatest one {@code <= offset}. */
    private int segmentIndexFor(long offset) {
        int lo = 0;
        int hi = segments.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (segments.get(mid).baseOffset() <= offset) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /**
     * Deletes old segments that break the retention limits.
     *
     * <p>Size: the oldest segment goes only if what remains still holds at least
     * {@code retentionBytes} (Kafka's rule: the limit is how much to keep, so the log
     * may exceed it by less than one segment). Age: the oldest segment goes once its
     * newest record is older than {@code retentionMs}. Both stop at the active segment.
     *
     * @param nowMillis current time from the broker clock
     * @return number of segments deleted
     */
    public synchronized int applyRetention(long nowMillis) {
        int deleted = 0;
        while (segments.size() > 1) {
            LogSegment oldest = segments.getFirst();
            boolean tooBig = policy.retentionBytes() != RetentionPolicy.UNLIMITED
                    && bytes - oldest.bytes() >= policy.retentionBytes();
            boolean tooOld = policy.retentionMs() != RetentionPolicy.UNLIMITED
                    && nowMillis - oldest.maxTimestamp() > policy.retentionMs();
            if (!tooBig && !tooOld) {
                break;
            }
            segments.removeFirst();
            bytes -= oldest.bytes();
            // The start offset jumps to the next segment's base: offsets are never reused.
            logStartOffset = segments.getFirst().baseOffset();
            deleted++;
        }
        return deleted;
    }

    /** @return which partition this is */
    public TopicPartition id() {
        return id;
    }

    /** @return first offset still stored */
    public synchronized long logStartOffset() {
        return logStartOffset;
    }

    /** @return offset the next appended record will get */
    public synchronized long logEndOffset() {
        return logEndOffset;
    }

    /** @return payload bytes currently stored */
    public synchronized long bytes() {
        return bytes;
    }

    /** @return base offsets of the segments, oldest first (the "file names") */
    public synchronized List<Long> segmentBaseOffsets() {
        return segments.stream().map(LogSegment::baseOffset).toList();
    }
}
