package com.tutorials.messagequeue.log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A contiguous run of records, the unit retention deletes. On disk this would be one
 * file named after its base offset (Kafka's {@code 00000000000000000042.log}).
 *
 * @author Animesh Kumar Dubey
 */
public final class LogSegment {

    private final long baseOffset;
    private final List<Record> records = new ArrayList<>();
    private long bytes;
    private long maxTimestamp = Long.MIN_VALUE;

    /**
     * Creates an empty segment.
     *
     * @param baseOffset offset of its first record
     */
    LogSegment(long baseOffset) {
        this.baseOffset = baseOffset;
    }

    void add(Record record) {
        records.add(record);
        bytes += record.sizeBytes();
        // Timestamps come from the broker clock and never go backwards, but keep the max
        // anyway: age retention must look at the newest record, not the last appended.
        maxTimestamp = Math.max(maxTimestamp, record.timestamp());
    }

    /** @return offset of the first record */
    public long baseOffset() {
        return baseOffset;
    }

    /** @return offset after the last record */
    public long nextOffset() {
        return baseOffset + records.size();
    }

    /** @return payload bytes held */
    public long bytes() {
        return bytes;
    }

    /** @return number of records */
    public int size() {
        return records.size();
    }

    /** @return newest record timestamp, or {@code Long.MIN_VALUE} when empty */
    public long maxTimestamp() {
        return maxTimestamp;
    }

    /** @return the records, read-only */
    public List<Record> records() {
        return Collections.unmodifiableList(records);
    }

    Record get(long offset) {
        // Offsets are dense inside a segment (no compaction here), so this is an index.
        return records.get((int) (offset - baseOffset));
    }
}
