package com.tutorials.kafka.consumer;

import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import java.util.HashMap;
import java.util.Map;

/**
 * Committed offsets, kept the way Kafka keeps them: as records in a compacted log (its
 * {@code __consumer_offsets} topic), keyed by group and partition, with an in-memory map of
 * the latest value for reads. Compaction keeps the log at one record per key however often
 * consumers commit.
 *
 * @author Animesh Kumar Dubey
 */
public final class OffsetStore {

    private final PartitionLog log;
    private final Map<String, Long> latest = new HashMap<>();
    private long commits;

    /** Creates a store whose log rolls every 64 KB and compacts on {@link #compact}. */
    public OffsetStore() {
        this.log = new PartitionLog(LogConfig.defaults().withSegmentBytes(64 * 1024).compacted(0));
    }

    private static String key(String group, TopicPartition tp) {
        return group + "/" + tp;
    }

    /**
     * @param group  group id
     * @param tp     partition
     * @param offset the next offset the group should read
     * @param now    current time
     */
    public void commit(String group, TopicPartition tp, long offset, long now) {
        String k = key(group, tp);
        log.append(k, Long.toString(offset), now, -1, -1, 0, now);
        latest.put(k, offset);
        commits++;
    }

    /**
     * @param group group id
     * @param tp    partition
     * @return the committed offset, or -1 if the group never committed one
     */
    public long committed(String group, TopicPartition tp) {
        return latest.getOrDefault(key(group, tp), -1L);
    }

    /**
     * Rebuilds the map from the log alone (what a new coordinator does after a failover).
     *
     * @return the committed offsets found in the log
     */
    public Map<String, Long> replay() {
        Map<String, Long> out = new HashMap<>();
        long from = log.logStartOffset();
        while (from < log.logEndOffset()) {
            var chunk = log.read(from, 10_000, log.logEndOffset());
            if (chunk.isEmpty()) {
                break;
            }
            for (Record r : chunk) {
                out.put(r.key(), Long.parseLong(r.value()));
            }
            from = chunk.get(chunk.size() - 1).offset() + 1;
        }
        return out;
    }

    /**
     * @param now current time
     * @return what compaction did
     */
    public PartitionLog.CompactionResult compact(long now) {
        return log.compact(now);
    }

    /** @return the underlying log */
    public PartitionLog log() {
        return log;
    }

    /** @return commits so far */
    public long commits() {
        return commits;
    }
}
