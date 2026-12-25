package com.tutorials.controlplane.control;

import com.tutorials.controlplane.support.TimeSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Who tried to change what, and what came of it. Attempts that were refused are in it as well:
 * they are often the interesting ones.
 *
 * @author Animesh Kumar Dubey
 */
public final class AuditLog {

    private static final int KEPT = 1_000;

    /**
     * One line.
     *
     * @param at      when
     * @param who     the operator, or a part of the system that acts by itself
     * @param what    the call
     * @param outcome the status and the reason
     */
    public record Entry(long at, String who, String what, String outcome) {
    }

    private final TimeSource clock;
    private final Deque<Entry> entries = new ArrayDeque<>();

    /**
     * Creates an empty log.
     *
     * @param clock gives the time of each line
     */
    public AuditLog(TimeSource clock) {
        this.clock = clock;
    }

    /**
     * Adds a line.
     *
     * @param who     the operator
     * @param what    the call
     * @param outcome what came of it
     */
    public synchronized void add(String who, String what, String outcome) {
        entries.add(new Entry(clock.nowMs(), who, what, outcome));
        if (entries.size() > KEPT) {
            entries.removeFirst();
        }
    }

    /** @return the last 1,000 lines, oldest first */
    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }
}
