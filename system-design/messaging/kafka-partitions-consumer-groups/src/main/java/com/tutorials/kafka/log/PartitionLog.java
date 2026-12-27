package com.tutorials.kafka.log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One replica of one partition: an append-only log split into segments.
 *
 * <ul>
 *   <li><b>Offsets</b> are assigned on append and never reused: {@code logEndOffset} (LEO)
 *       is the next one. Compaction removes records but keeps every survivor's offset, so
 *       offsets can have gaps.</li>
 *   <li><b>Segments</b> roll when the active one reaches {@code segment.bytes} or
 *       {@code segment.ms}; only sealed segments are deleted or compacted.</li>
 *   <li><b>Retention</b> deletes whole sealed segments from the front, by age of their
 *       newest record or while the partition is over its size limit, and moves the log
 *       start offset forward.</li>
 *   <li><b>Compaction</b> keeps only the newest record per key in sealed segments, and drops
 *       a tombstone once it is older than {@code delete.retention.ms}.</li>
 * </ul>
 * Not thread-safe; the cluster holds one lock.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionLog {

    /**
     * What a retention pass deleted.
     *
     * @param segments      segments deleted
     * @param records       records deleted
     * @param bytes         bytes freed
     * @param logStartOffset log start offset afterwards
     */
    public record RetentionResult(int segments, long records, long bytes, long logStartOffset) {
    }

    /**
     * What a compaction pass did.
     *
     * @param recordsBefore     records in the log before
     * @param recordsAfter      records after
     * @param tombstonesRemoved tombstones old enough to drop
     * @param bytesBefore       bytes before
     * @param bytesAfter        bytes after
     */
    public record CompactionResult(long recordsBefore, long recordsAfter, long tombstonesRemoved, long bytesBefore,
                                   long bytesAfter) {
    }

    private final LogConfig config;
    private final List<Segment> segments = new ArrayList<>();
    /** Leader epoch to the first offset written in it (Kafka's leader epoch checkpoint). */
    private final TreeMap<Integer, Long> epochStart = new TreeMap<>();
    private long logStartOffset;
    private long logEndOffset;

    /**
     * @param config segment, retention and compaction settings
     */
    public PartitionLog(LogConfig config) {
        this.config = config;
    }

    /** @return the settings */
    public LogConfig config() {
        return config;
    }

    /** @return first offset still readable */
    public long logStartOffset() {
        return logStartOffset;
    }

    /** @return the next offset to be assigned (LEO) */
    public long logEndOffset() {
        return logEndOffset;
    }

    /**
     * Appends a record as the leader, assigning the next offset.
     *
     * @param key         key or null
     * @param value       value or null (tombstone)
     * @param timestamp   create time in microseconds
     * @param producerId  idempotent producer id or -1
     * @param sequence    sequence number or -1
     * @param leaderEpoch epoch of the appending leader
     * @param now         current time, to decide whether to roll the segment
     * @return the record as stored
     */
    public Record append(String key, String value, long timestamp, long producerId, int sequence, int leaderEpoch,
                         long now) {
        Record r = new Record(logEndOffset, key, value, timestamp, producerId, sequence, leaderEpoch);
        appendRecord(r, now);
        return r;
    }

    /**
     * Appends a record copied from the leader, keeping its offset (a follower).
     *
     * @param r   the leader's record; its offset must be at least the log end offset
     * @param now current time
     */
    public void appendReplica(Record r, long now) {
        if (r.offset() < logEndOffset) {
            throw new IllegalStateException("replica append of offset " + r.offset() + " below LEO " + logEndOffset);
        }
        appendRecord(r, now);
    }

    private void appendRecord(Record r, long now) {
        Segment active = segments.isEmpty() ? null : segments.get(segments.size() - 1);
        if (active == null || active.sealed
                || (active.size() > 0 && (active.bytes + r.sizeBytes() > config.segmentBytes()
                        || now - active.createdMicros >= config.segmentMicros()))) {
            if (active != null) {
                active.sealed = true;
            }
            active = new Segment(r.offset(), now);
            segments.add(active);
        }
        active.add(r);
        epochStart.putIfAbsent(r.leaderEpoch(), r.offset());
        logEndOffset = r.offset() + 1;
    }

    /**
     * Reads records from an offset.
     *
     * @param from       first offset wanted
     * @param maxRecords at most this many
     * @param upTo       exclusive upper bound (the high watermark for consumers, the log end
     *                   offset for followers)
     * @return records in offset order (may skip compacted offsets)
     * @throws OffsetOutOfRangeException if {@code from} is below the log start or past the end
     */
    public List<Record> read(long from, int maxRecords, long upTo) {
        if (from < logStartOffset || from > logEndOffset) {
            throw new OffsetOutOfRangeException(from, logStartOffset, logEndOffset);
        }
        List<Record> out = new ArrayList<>();
        int s = segmentIndex(from);
        if (s < 0) {
            return out;
        }
        for (; s < segments.size() && out.size() < maxRecords; s++) {
            Segment seg = segments.get(s);
            for (int i = seg.indexOf(from); i < seg.records.size() && out.size() < maxRecords; i++) {
                Record r = seg.records.get(i);
                if (r.offset() >= upTo) {
                    return out;
                }
                out.add(r);
            }
        }
        return out;
    }

    /**
     * @param offset an offset
     * @return the record at exactly that offset, or null (never written, compacted or deleted)
     */
    public Record recordAt(long offset) {
        if (offset < logStartOffset || offset >= logEndOffset) {
            return null;
        }
        int s = segmentIndex(offset);
        if (s < 0) {
            return null;
        }
        Segment seg = segments.get(s);
        int i = seg.indexOf(offset);
        return i < seg.records.size() && seg.records.get(i).offset() == offset ? seg.records.get(i) : null;
    }

    private int segmentIndex(long offset) {
        int lo = 0;
        int hi = segments.size() - 1;
        int found = segments.isEmpty() ? -1 : 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (segments.get(mid).baseOffset <= offset) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    /**
     * Removes every record at or after {@code offset}: a replica whose tail diverged from
     * the new leader's log (records the old leader appended that nobody else copied).
     *
     * @param offset new log end offset
     * @return records removed
     */
    public List<Record> truncateTo(long offset) {
        List<Record> removed = new ArrayList<>();
        if (offset >= logEndOffset) {
            return removed;
        }
        for (int s = segments.size() - 1; s >= 0; s--) {
            Segment seg = segments.get(s);
            if (seg.baseOffset >= offset) {
                removed.addAll(0, seg.records);
                segments.remove(s);
                continue;
            }
            int i = seg.indexOf(offset);
            List<Record> tail = new ArrayList<>(seg.records.subList(i, seg.records.size()));
            removed.addAll(0, tail);
            Segment kept = new Segment(seg.baseOffset, seg.createdMicros, new ArrayList<>(seg.records.subList(0, i)));
            segments.set(s, kept);
            break;
        }
        logEndOffset = Math.max(offset, logStartOffset);
        epochStart.values().removeIf(start -> start >= logEndOffset);
        return removed;
    }

    /**
     * Deletes sealed segments that are past the time or size limit (delete policy only).
     *
     * @param now current time in microseconds
     * @return what was deleted
     */
    public RetentionResult enforceRetention(long now) {
        return enforceRetention(now, Long.MAX_VALUE);
    }

    /**
     * The same, but only for segments whose records are all below {@code committed}: a record
     * that is not committed yet must not be deleted, however old its timestamp is.
     *
     * @param now       current time in microseconds
     * @param committed the partition's high watermark
     * @return what was deleted
     */
    public RetentionResult enforceRetention(long now, long committed) {
        int deleted = 0;
        long records = 0;
        long bytes = 0;
        if (!config.compact()) {
            long total = sizeBytes();
            while (segments.size() > 1 && segments.get(0).sealed && segments.get(1).baseOffset <= committed) {
                Segment first = segments.get(0);
                boolean tooOld = config.retentionMicros() >= 0 && now - first.maxTimestamp > config.retentionMicros();
                boolean tooBig = config.retentionBytes() >= 0 && total - first.bytes >= config.retentionBytes();
                if (!tooOld && !tooBig) {
                    break;
                }
                segments.remove(0);
                total -= first.bytes;
                deleted++;
                records += first.size();
                bytes += first.bytes;
                logStartOffset = segments.get(0).baseOffset;
            }
        }
        return new RetentionResult(deleted, records, bytes, logStartOffset);
    }

    /**
     * Compacts the sealed segments: a record survives only if it is the newest for its key
     * anywhere in the log; a newest record that is a tombstone survives only while it is
     * younger than {@code delete.retention.ms}. Offsets of survivors do not change.
     *
     * @param now current time in microseconds
     * @return before and after counts
     */
    public CompactionResult compact(long now) {
        return compact(now, Long.MAX_VALUE);
    }

    /**
     * The same, but only for sealed segments whose records are all below {@code committed}, and
     * only committed records replace older ones: a newer record that may still be truncated
     * must not remove the committed value before it.
     *
     * @param now       current time in microseconds
     * @param committed the partition's high watermark
     * @return before and after counts
     */
    public CompactionResult compact(long now, long committed) {
        long recordsBefore = recordCount();
        long bytesBefore = sizeBytes();
        Map<String, Long> newest = new HashMap<>();
        for (Segment seg : segments) {
            for (Record r : seg.records) {
                if (r.key() != null && r.offset() < committed) {
                    newest.put(r.key(), r.offset());
                }
            }
        }
        long tombstones = 0;
        for (int s = 0; s < segments.size(); s++) {
            Segment seg = segments.get(s);
            if (!seg.sealed || seg.lastOffset() >= committed) {
                continue;
            }
            List<Record> kept = new ArrayList<>();
            for (Record r : seg.records) {
                boolean latest = r.key() == null || newest.get(r.key()) == r.offset();
                if (!latest) {
                    continue;
                }
                if (r.tombstone() && now - r.timestampMicros() > config.deleteRetentionMicros()) {
                    tombstones++;
                    continue;
                }
                kept.add(r);
            }
            Segment cleaned = new Segment(seg.baseOffset, seg.createdMicros, kept);
            cleaned.sealed = true;
            segments.set(s, cleaned);
        }
        segments.removeIf(seg -> seg.sealed && seg.size() == 0); // the active segment is never sealed
        return new CompactionResult(recordsBefore, recordCount(), tombstones, bytesBefore, sizeBytes());
    }

    /**
     * Empties the log and restarts it at {@code offset}: a follower that is so far behind
     * that the leader has already deleted the records it needs next.
     *
     * @param offset new log start and end offset
     */
    public void resetTo(long offset) {
        segments.clear();
        epochStart.clear();
        logStartOffset = offset;
        logEndOffset = offset;
    }

    /** @return records in the log */
    public long recordCount() {
        long n = 0;
        for (Segment s : segments) {
            n += s.size();
        }
        return n;
    }

    /** @return bytes in the log */
    public long sizeBytes() {
        long n = 0;
        for (Segment s : segments) {
            n += s.bytes;
        }
        return n;
    }

    /** @return the segments, oldest first (read-only) */
    public List<Segment> segments() {
        return Collections.unmodifiableList(segments);
    }

    /**
     * Where the history this log shares with another replica's log ends. One leader writes all
     * records of an epoch, so two logs agree up to the end of the last epoch both hold, or to
     * where the shorter of the two copies of that epoch stops.
     *
     * @param other the current leader's log
     * @return the first offset at which the logs may differ
     */
    public long sharedEnd(PartitionLog other) {
        for (int epoch : epochStart.descendingKeySet()) {
            if (other.epochStart.containsKey(epoch)) {
                return Math.min(epochEnd(epoch), other.epochEnd(epoch));
            }
        }
        return Math.min(logStartOffset, other.logEndOffset);
    }

    /**
     * Takes over where the leader's epochs start, for the part that has been copied. The copied
     * records alone may not show it: compaction can have removed the first ones of an epoch.
     *
     * @param lead the current leader's log
     */
    public void copyEpochs(PartitionLog lead) {
        lead.epochStart.forEach((epoch, start) -> {
            if (start < logEndOffset) {
                epochStart.put(epoch, start);
            }
        });
    }

    private long epochEnd(int epoch) {
        Map.Entry<Integer, Long> next = epochStart.higherEntry(epoch);
        return next == null ? logEndOffset : next.getValue();
    }
}
