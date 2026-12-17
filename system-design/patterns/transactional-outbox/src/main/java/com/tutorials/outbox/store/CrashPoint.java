package com.tutorials.outbox.store;

/**
 * Where a simulated process crash interrupts {@link Database#commit}.
 *
 * @author Animesh Kumar Dubey
 */
public enum CrashPoint {
    /** The changes are in the log but the COMMIT record is not: recovery drops them all. */
    AFTER_CHANGES_BEFORE_COMMIT_RECORD,
    /** The COMMIT record is in the log but the tables were not updated: recovery redoes it. */
    AFTER_COMMIT_RECORD_BEFORE_APPLY
}
