package com.tutorials.indexing.table;

import com.tutorials.indexing.btree.Key;
import java.util.ArrayDeque;

/**
 * An online index build (like {@code CREATE INDEX CONCURRENTLY} in PostgreSQL or an online
 * {@code ALTER TABLE ... ADD INDEX} in MySQL): the table stays writable while the index is filled.
 *
 * <ol>
 *   <li><b>Start.</b> The index is created in state {@code BUILDING}: never read, and every
 *       insert, delete or update of the table is appended to a change log instead.</li>
 *   <li><b>Backfill.</b> {@link #step()} reads the next {@code batchRows} rows with an id up to the
 *       snapshot taken at the start (in id order, which is heap order) and inserts their entries.
 *       The caller runs other statements between steps; the saved cursor is the last id done (a
 *       real engine writes it to disk, here it is a field).</li>
 *   <li><b>Catch-up.</b> When the backfill reaches the snapshot, each further step applies up to
 *       {@code batchRows} logged changes in order; the step that empties the log marks the index
 *       {@code READY}. Writers wait only while a step runs, in both phases.</li>
 * </ol>
 * Inserting an entry that is already there replaces it, so a batch repeated after a crash adds
 * nothing twice ({@link #crashMidBatch}). Without the change log ({@code catchUp = false}, the bug
 * variant) every row written during the backfill is missing from the finished index.
 *
 * @author Animesh Kumar Dubey
 */
public final class IndexBuild {

    /** Where the build is. */
    public enum Phase {
        /** Copying existing rows. */
        BACKFILL,
        /** Applying the log of concurrent changes. */
        CATCH_UP,
        /** Done: the index is readable. */
        READY
    }

    private record Change(boolean insert, Row row) {
    }

    private final Table table;
    private final Table.Index index;
    private final long snapshotMaxId;
    private final int batchRows;
    private final boolean catchUp;
    private final ArrayDeque<Change> log = new ArrayDeque<>();
    private Phase phase = Phase.BACKFILL;
    private long cursor;
    private long backfilled;
    private long logged;
    private long applied;
    private long batches;
    private long crashes;
    private long catchUpSteps;
    private long finalCatchUp;

    IndexBuild(Table table, Table.Index index, long snapshotMaxId, int batchRows, boolean catchUp) {
        if (batchRows < 1) {
            throw new IllegalArgumentException("batch must hold at least one row");
        }
        this.table = table;
        this.index = index;
        this.snapshotMaxId = snapshotMaxId;
        this.batchRows = batchRows;
        this.catchUp = catchUp;
    }

    void logInsert(Row row) {
        if (catchUp) {
            log.add(new Change(true, row));
            logged++;
        }
    }

    void logDelete(Row row) {
        if (catchUp) {
            log.add(new Change(false, row));
            logged++;
        }
    }

    /**
     * Does one unit of work: one backfill batch, or one catch-up step.
     *
     * @return the phase after the step
     */
    public Phase step() {
        if (phase == Phase.BACKFILL) {
            int[] seen = new int[1];
            long[] last = {cursor};
            backfill(batchRows, seen, last);
            cursor = last[0];
            batches++;
            if (seen[0] < batchRows || cursor >= snapshotMaxId) {
                phase = Phase.CATCH_UP;
            }
            return phase;
        }
        if (phase == Phase.CATCH_UP) {
            IndexDef def = index.def();
            int n = 0;
            while (!log.isEmpty() && n < batchRows) {
                Change c = log.poll();
                n++;
                if (!def.matches(c.row())) {
                    continue;
                }
                if (c.insert()) {
                    index.tree().put(def.key(c.row()), Table.entry(def, c.row(), table.pageOf(c.row().id())));
                } else {
                    index.tree().remove(def.key(c.row()));
                }
                applied++;
            }
            catchUpSteps++;
            if (log.isEmpty()) {
                finalCatchUp = n;
                index.ready();
                phase = Phase.READY;
            }
        }
        return phase;
    }

    private void backfill(int limit, int[] seen, long[] last) {
        if (cursor >= snapshotMaxId) {
            return;
        }
        IndexDef def = index.def();
        table.primaryKey().tree().scan(Key.of(cursor + 1), Key.of(snapshotMaxId), limit, (k, v) -> {
            long id = k.part(0);
            Row r = table.fetch(((Table.Entry) v).page(), id);
            if (r != null && def.matches(r)) {
                index.tree().put(def.key(r), Table.entry(def, r, ((Table.Entry) v).page()));
                backfilled++;
            }
            seen[0]++;
            last[0] = id;
            return true;
        });
    }

    /**
     * A crash in the middle of a batch: {@code rows} rows are inserted but the cursor is not
     * persisted, so the next {@link #step()} repeats them (harmlessly).
     *
     * @param rows rows processed before the crash
     */
    public void crashMidBatch(int rows) {
        if (phase != Phase.BACKFILL) {
            return;
        }
        backfill(rows, new int[1], new long[] {cursor});
        crashes++;
    }

    /**
     * Runs the build to the end with no concurrent statements.
     *
     * @return the steps taken
     */
    public int runToCompletion() {
        int steps = 0;
        while (step() != Phase.READY) {
            steps++;
        }
        return steps + 1;
    }

    /** @return the current phase */
    public Phase phase() {
        return phase;
    }

    /** @return share of the snapshot backfilled, at most 0.99 until the index is ready, then 1 */
    public double progress() {
        if (phase == Phase.READY) {
            return 1.0; // also when the last rows of the snapshot were deleted before the cursor got there
        }
        return snapshotMaxId == 0 ? 0 : Math.min(0.99, (double) cursor / snapshotMaxId);
    }

    /** @return the largest row id the backfill copies */
    public long snapshotMaxId() {
        return snapshotMaxId;
    }

    /** @return entries inserted by the backfill (repeats after a crash included) */
    public long backfilled() {
        return backfilled;
    }

    /** @return concurrent changes logged */
    public long logged() {
        return logged;
    }

    /** @return logged changes applied */
    public long applied() {
        return applied;
    }

    /** @return backfill batches run */
    public long batches() {
        return batches;
    }

    /** @return crashes survived */
    public long crashes() {
        return crashes;
    }

    /** @return catch-up steps run */
    public long catchUpSteps() {
        return catchUpSteps;
    }

    /** @return log entries applied by the step that made the index ready */
    public long finalCatchUp() {
        return finalCatchUp;
    }

    /** @return whether concurrent changes are logged */
    public boolean catchUp() {
        return catchUp;
    }
}
