package com.tutorials.controlplane.control;

import com.tutorials.controlplane.support.TimeSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Who tried to change what, and what came of it. Attempts that were refused are in it as well:
 * they are often the interesting ones. It lives in memory and ends with the admin system.
 *
 * @author Animesh Kumar Dubey
 */
public final class AuditLog {

    /** Who, for a call without a good login. */
    static final String NOBODY = "unknown";

    private static final int KEPT = 1_000;
    /** Calls without a login have a small part of their own. Otherwise anybody could push all other lines out. */
    private static final int KEPT_OF_NOBODY = 100;
    private static final int LONGEST_CALL = 200;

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
        entries.add(new Entry(clock.nowMs(), who, what.substring(0, Math.min(LONGEST_CALL, what.length())), outcome));
        boolean nobody = who.equals(NOBODY);
        List<Entry> alike = entries.stream().filter(e -> e.who().equals(NOBODY) == nobody).toList();
        if (alike.size() > (nobody ? KEPT_OF_NOBODY : KEPT)) {
            // Of two equal lines this takes the older one away.
            entries.remove(alike.getFirst());
        }
    }

    /** @return the last 1,000 lines of operators and the last 100 of calls without a login, oldest first */
    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }
}
