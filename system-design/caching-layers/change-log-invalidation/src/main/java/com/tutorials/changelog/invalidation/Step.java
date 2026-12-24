package com.tutorials.changelog.invalidation;

/**
 * The points at which a crash can hit the invalidator.
 *
 * @author Animesh Kumar Dubey
 */
public enum Step {
    /** A log record was read and its keys were put into the per-node queues. */
    RECORD_QUEUED,
    /** A packet was built; nothing of it was applied. */
    PACKET_BUILT,
    /** The node applied one more delete of the packet. */
    DELETE_APPLIED,
    /** The node acknowledged the whole packet. */
    PACKET_ACKED,
    /** A node that missed too much was flushed. */
    NODE_FLUSHED,
    /** A node that had caught up was opened. */
    NODE_OPENED,
    /** The new position was written to durable storage. */
    POSITION_SAVED
}
