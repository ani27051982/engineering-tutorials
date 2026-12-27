package com.tutorials.changelog.db;

import java.util.ArrayList;
import java.util.List;

/**
 * One partition of the database's commit log: an append-only list of {@link Change}s that
 * readers follow by position. Reading removes nothing, so a reader that was away continues where
 * it stopped. Old records go only when {@link #truncateBefore} is called, as a database does
 * when its log retention time is over.
 *
 * @author Animesh Kumar Dubey
 */
public final class CommitLog {

    private final List<Change> records = new ArrayList<>();
    private long first;
    private long lastVersion;

    /**
     * Appends a change. Only {@link Database} calls this, inside its commit.
     *
     * @param change the change, at position {@link #next()}
     */
    synchronized void append(Change change) {
        records.add(change);
        lastVersion = change.version();
    }

    /** @return the oldest position still in the log */
    public synchronized long first() {
        return first;
    }

    /** @return the position the next change will get */
    public synchronized long next() {
        return first + records.size();
    }

    /** @return version of the last change ever appended, 0 for none (kept when records are removed) */
    public synchronized long lastVersion() {
        return lastVersion;
    }

    /**
     * Reads changes in order.
     *
     * @param from        first position wanted
     * @param limit       most records to return
     * @param committedBy return only changes committed at or before this time (models log lag)
     * @return the changes, oldest first
     * @throws LogTruncatedException if {@code from} is no longer in the log
     */
    public synchronized List<Change> read(long from, int limit, long committedBy) {
        if (from < first) {
            throw new LogTruncatedException(from, first);
        }
        List<Change> out = new ArrayList<>();
        for (int i = (int) (from - first); i < records.size() && out.size() < limit; i++) {
            Change c = records.get(i);
            if (c.committedAt() > committedBy) {
                break;
            }
            out.add(c);
        }
        return out;
    }

    /**
     * Looks at one record without the danger that the log is cut between two calls.
     *
     * @param position position wanted
     * @return the change there, the oldest one left if that one was removed, or null at the end of the log
     */
    public synchronized Change oldestFrom(long position) {
        long index = Math.max(position, first) - first;
        return index < records.size() ? records.get((int) index) : null;
    }

    /**
     * Removes old records.
     *
     * @param position the oldest position to keep
     */
    public synchronized void truncateBefore(long position) {
        long keep = Math.clamp(position, first, next());
        records.subList(0, (int) (keep - first)).clear();
        first = keep;
    }
}
