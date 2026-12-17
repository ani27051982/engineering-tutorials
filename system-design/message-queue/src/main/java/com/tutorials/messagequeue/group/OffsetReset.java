package com.tutorials.messagequeue.group;

/**
 * Where to start when a partition has no usable committed offset: none yet, or one
 * that retention already deleted (Kafka's {@code auto.offset.reset}).
 *
 * @author Animesh Kumar Dubey
 */
public enum OffsetReset {
    /** Start at the oldest record still stored: nothing retained is skipped. */
    EARLIEST,
    /** Start at the end: only records produced from now on. */
    LATEST
}
