package com.tutorials.messagequeue.log;

/**
 * How a partition is split into segments and when old segments are deleted.
 *
 * <p>Retention works on whole segments, never single records: deleting a file is
 * cheap, rewriting one is not. So the log may hold a little more than the limits
 * until the next segment fills up.
 *
 * @param segmentBytes   roll a new segment when the active one would grow past this
 * @param retentionBytes keep at least this many bytes; older segments beyond it are deleted
 *                       ({@link #UNLIMITED} to disable)
 * @param retentionMs    delete a segment once its newest record is older than this
 *                       ({@link #UNLIMITED} to disable)
 *
 * @author Animesh Kumar Dubey
 */
public record RetentionPolicy(int segmentBytes, long retentionBytes, long retentionMs) {

    /** Disables a limit. */
    public static final long UNLIMITED = -1;

    /** Validates the fields. */
    public RetentionPolicy {
        if (segmentBytes <= 0) {
            throw new IllegalArgumentException("segmentBytes must be > 0");
        }
        if (retentionBytes < UNLIMITED || retentionMs < UNLIMITED) {
            throw new IllegalArgumentException("retention limits must be >= 0 or UNLIMITED");
        }
    }

    /**
     * Keeps everything, in segments of the given size.
     *
     * @param segmentBytes segment size
     * @return a policy with no retention limits
     */
    public static RetentionPolicy keepForever(int segmentBytes) {
        return new RetentionPolicy(segmentBytes, UNLIMITED, UNLIMITED);
    }
}
