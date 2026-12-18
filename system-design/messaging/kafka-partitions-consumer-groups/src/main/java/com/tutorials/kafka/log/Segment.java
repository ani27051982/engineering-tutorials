package com.tutorials.kafka.log;

import java.util.ArrayList;
import java.util.List;

/**
 * One segment file of a partition log: records from {@code baseOffset} on. Only the last
 * (active) segment takes appends; retention deletes and compaction rewrites whole sealed
 * segments, which is why both work in segment-sized steps.
 *
 * @author Animesh Kumar Dubey
 */
public final class Segment {

    final long baseOffset;
    final long createdMicros;
    final List<Record> records;
    long bytes;
    long maxTimestamp = Long.MIN_VALUE;
    boolean sealed;

    Segment(long baseOffset, long createdMicros) {
        this(baseOffset, createdMicros, new ArrayList<>());
    }

    Segment(long baseOffset, long createdMicros, List<Record> records) {
        this.baseOffset = baseOffset;
        this.createdMicros = createdMicros;
        this.records = records;
        for (Record r : records) {
            bytes += r.sizeBytes();
            maxTimestamp = Math.max(maxTimestamp, r.timestampMicros());
        }
    }

    void add(Record r) {
        records.add(r);
        bytes += r.sizeBytes();
        maxTimestamp = Math.max(maxTimestamp, r.timestampMicros());
    }

    /** @return offset of the first record the segment was created for */
    public long baseOffset() {
        return baseOffset;
    }

    /** @return records still in the segment */
    public int size() {
        return records.size();
    }

    /** @return bytes on disk */
    public long bytes() {
        return bytes;
    }

    /** @return false for the active segment */
    public boolean sealed() {
        return sealed;
    }

    /** @return offset of the last record, or baseOffset - 1 when empty */
    public long lastOffset() {
        return records.isEmpty() ? baseOffset - 1 : records.get(records.size() - 1).offset();
    }

    /**
     * Index of the first record with an offset of at least {@code offset} (offsets can have
     * gaps after compaction, so this is a binary search, not {@code offset - baseOffset}).
     */
    int indexOf(long offset) {
        int lo = 0;
        int hi = records.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (records.get(mid).offset() < offset) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
