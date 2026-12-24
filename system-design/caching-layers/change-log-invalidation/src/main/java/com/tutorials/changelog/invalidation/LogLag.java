package com.tutorials.changelog.invalidation;

import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.CommitLog;
import com.tutorials.changelog.db.Database;
import java.util.List;

/**
 * How far a reader is behind the end of the commit log. It is computed from positions alone, so
 * it can also be asked for an invalidator that is not running, which is when it matters most.
 *
 * @param records   records from the reader's position to the end
 * @param ageMicros age of the oldest of them, 0 when there is none
 * @author Animesh Kumar Dubey
 */
public record LogLag(long records, long ageMicros) {

    /**
     * Measures the lag.
     *
     * @param db        whose log
     * @param positions next position to settle, per partition
     * @param now       current time
     * @return the lag
     */
    public static LogLag of(Database db, List<Long> positions, long now) {
        long records = 0;
        long oldest = now;
        for (int p = 0; p < positions.size(); p++) {
            CommitLog log = db.log(p);
            records += log.next() - positions.get(p);
            for (Change c : log.read(Math.max(positions.get(p), log.first()), 1, now)) {
                oldest = Math.min(oldest, c.committedAt());
            }
        }
        return new LogLag(records, now - oldest);
    }
}
