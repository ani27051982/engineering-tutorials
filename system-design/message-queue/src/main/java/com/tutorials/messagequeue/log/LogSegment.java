package com.tutorials.messagequeue.log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A contiguous run of records, the unit retention deletes. On disk this would be one
 * file named after its base offset (Kafka's {@code 00000000000000000042.log}).
 *
 * <p>Next to the log file a broker keeps two sparse indexes, modelled here:
 * <ul>
 *   <li>the <b>offset index</b> ({@code .index}): every {@code indexIntervalBytes} of
 *       appended data it notes (offset, byte position), so a read binary-searches the
 *       index and then scans about one interval of the file instead of the whole
 *       segment (here only {@link #lookup} does that; reads of this in-memory log take the
 *       record straight from a list);</li>
 *   <li>the <b>time index</b> ({@code .timeindex}): (largest timestamp so far, offset) at
 *       the same points, so "the first offset at or after 09:00" needs no full scan
 *       either (Kafka's {@code ListOffsets} by timestamp, used to rewind a group to a
 *       point in time).</li>
 * </ul>
 * Both are sparse on purpose: with one entry per record the index would be several times
 * larger for 1 KB records, and as large as the data itself for records of a few bytes.
 *
 * @author Animesh Kumar Dubey
 */
public final class LogSegment {

    private final long baseOffset;
    private final List<Record> records = new ArrayList<>();
    private long bytes;
    private long maxTimestamp = Long.MIN_VALUE;
    private final int indexIntervalBytes;
    /** Byte position of each record in the segment file (dense; the "file" itself). */
    private final List<Long> positions = new ArrayList<>();
    /** Sparse offset index: {offset, position}. */
    private final List<long[]> offsetIndex = new ArrayList<>();
    /** Sparse time index: {largest timestamp so far, offset}. */
    private final List<long[]> timeIndex = new ArrayList<>();
    private long bytesSinceLastIndexEntry;

    /**
     * Creates an empty segment with the default index interval (4096 bytes, Kafka's
     * {@code index.interval.bytes}).
     *
     * @param baseOffset offset of its first record
     */
    LogSegment(long baseOffset) {
        this(baseOffset, 4096);
    }

    /**
     * Creates an empty segment.
     *
     * @param baseOffset         offset of its first record
     * @param indexIntervalBytes bytes appended between two index entries
     */
    LogSegment(long baseOffset, int indexIntervalBytes) {
        if (indexIntervalBytes < 1) {
            throw new IllegalArgumentException("indexIntervalBytes must be >= 1");
        }
        this.baseOffset = baseOffset;
        this.indexIntervalBytes = indexIntervalBytes;
    }

    void add(Record record) {
        // Same rule as Kafka: once more than one interval of bytes went in since the last
        // entry, index the record about to be written (the first record needs no entry:
        // a lookup that finds nothing starts at position 0).
        if (bytesSinceLastIndexEntry > indexIntervalBytes) {
            offsetIndex.add(new long[] {record.offset(), bytes});
            timeIndex.add(new long[] {Math.max(maxTimestamp, record.timestamp()), record.offset()});
            bytesSinceLastIndexEntry = 0;
        }
        positions.add(bytes);
        records.add(record);
        bytesSinceLastIndexEntry += record.sizeBytes();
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

    /**
     * Finds a record's byte position the way a broker does: binary search in the sparse
     * offset index for the last entry at or before {@code offset}, then scan forward.
     *
     * @param offset an offset inside this segment
     * @return where the lookup started and how far it had to scan
     */
    IndexLookup lookup(long offset) {
        if (offset < baseOffset || offset >= nextOffset()) {
            throw new IllegalArgumentException("offset " + offset + " is not in segment " + baseOffset);
        }
        int i = floor(offsetIndex, offset, 0);
        long startOffset = i < 0 ? baseOffset : offsetIndex.get(i)[0];
        long startPosition = i < 0 ? 0 : offsetIndex.get(i)[1];
        return new IndexLookup(baseOffset, fileName(baseOffset, ".log"), offset, startOffset, startPosition,
                positions.get((int) (offset - baseOffset)), offset - startOffset);
    }

    /**
     * First offset in this segment whose timestamp is at or after {@code timestamp}.
     *
     * @param timestamp epoch milliseconds
     * @return the offset, or -1 when every record is older
     */
    long offsetForTimestamp(long timestamp) {
        if (records.isEmpty() || maxTimestamp < timestamp) {
            return -1;
        }
        // Start from the last time-index entry whose timestamp is still below the target:
        // every record before it is older, so the scan may skip them.
        int lo = floor(timeIndex, timestamp - 1, 0);
        long start = lo < 0 ? baseOffset : timeIndex.get(lo)[1];
        for (long o = start; o < nextOffset(); o++) {
            if (get(o).timestamp() >= timestamp) {
                return o;
            }
        }
        return -1;
    }

    /** @return the sparse offset index as {offset, position} pairs */
    public List<long[]> offsetIndexEntries() {
        return offsetIndex.stream().map(long[]::clone).toList();
    }

    /** @return the sparse time index as {timestamp, offset} pairs */
    public List<long[]> timeIndexEntries() {
        return timeIndex.stream().map(long[]::clone).toList();
    }

    /**
     * Kafka's file name: the base offset padded to 20 digits.
     *
     * @param baseOffset base offset of the segment
     * @param suffix     {@code .log}, {@code .index} or {@code .timeindex}
     * @return for example {@code 00000000000000000042.log}
     */
    public static String fileName(long baseOffset, String suffix) {
        return String.format("%020d%s", baseOffset, suffix);
    }

    /** Index of the last entry whose column {@code col} is {@code <= key}, or -1. */
    private static int floor(List<long[]> index, long key, int col) {
        int lo = 0;
        int hi = index.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (index.get(mid)[col] <= key) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    Record get(long offset) {
        // Offsets are dense inside a segment (no compaction here), so this is an index.
        return records.get((int) (offset - baseOffset));
    }
}
