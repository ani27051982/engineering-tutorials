package com.tutorials.kafka.log;

/**
 * Per-topic log settings, named after the Kafka topic configs they model.
 *
 * @param segmentBytes          {@code segment.bytes}: roll to a new segment past this size
 * @param segmentMicros         {@code segment.ms}: roll an active segment this old
 * @param retentionMicros       {@code retention.ms}: delete sealed segments whose newest record
 *                              is older; -1 keeps forever
 * @param retentionBytes        {@code retention.bytes}: delete the oldest sealed segments while
 *                              the partition is bigger; -1 means no limit
 * @param compact               {@code cleanup.policy=compact}: keep the latest record per key
 *                              instead of deleting by age or size
 * @param deleteRetentionMicros {@code delete.retention.ms}: how long a tombstone survives
 *                              compaction, so slow readers still see the delete
 * @author Animesh Kumar Dubey
 */
public record LogConfig(int segmentBytes, long segmentMicros, long retentionMicros, long retentionBytes,
                        boolean compact, long deleteRetentionMicros) {

    /** @return 1 MB segments rolled hourly, kept 7 days, no size limit, delete policy */
    public static LogConfig defaults() {
        return new LogConfig(1 << 20, 3_600_000_000L, 7L * 24 * 3_600_000_000L, -1, false, 86_400_000_000L);
    }

    /**
     * @param bytes segment size
     * @return a copy with another segment size
     */
    public LogConfig withSegmentBytes(int bytes) {
        return new LogConfig(bytes, segmentMicros, retentionMicros, retentionBytes, compact, deleteRetentionMicros);
    }

    /**
     * @param micros retention by time, -1 for none
     * @param bytes  retention by size, -1 for none
     * @return a copy with other retention limits
     */
    public LogConfig withRetention(long micros, long bytes) {
        return new LogConfig(segmentBytes, segmentMicros, micros, bytes, compact, deleteRetentionMicros);
    }

    /**
     * @param deleteRetention how long tombstones survive compaction
     * @return a compacted copy
     */
    public LogConfig compacted(long deleteRetention) {
        return new LogConfig(segmentBytes, segmentMicros, -1, -1, true, deleteRetention);
    }
}
