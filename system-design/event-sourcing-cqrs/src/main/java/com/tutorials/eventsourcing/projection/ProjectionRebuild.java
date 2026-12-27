package com.tutorials.eventsourcing.projection;

import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.util.List;
import java.util.Objects;

/**
 * Rebuilds a read model at scale: replay history into a new projection in batches while
 * the old one keeps serving, then switch.
 *
 * <ol>
 *   <li>Create an empty projection (in production: a new table, {@code summary_v2}).</li>
 *   <li>Read the global stream in batches of {@code batchSize} and apply them. Live
 *       writes continue meanwhile, so the head keeps moving.</li>
 *   <li>When the new projection is within {@code switchWithin} events of the head, stop
 *       reading batches. {@link SwitchableReadModel#switchTo} applies the last few events
 *       and only then moves the queries over. Switching first and catching up afterwards
 *       would serve balances that go back in time.</li>
 *   <li>Drop the old table later, once nothing reads it.</li>
 * </ol>
 * Throwing the old read model away first and replaying in place would serve empty or
 * partial answers for the whole replay.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProjectionRebuild {

    /**
     * What a rebuild did.
     *
     * @param batches               batches read
     * @param eventsReplayed        events read in those batches
     * @param headAtStart           store head when the rebuild started
     * @param switchedAtPosition    new projection's position right after the switch
     * @param appendedDuringRebuild events written by live traffic while it ran
     * @param finalPosition         new projection's position when the rebuild returned
     */
    public record Result(int batches, long eventsReplayed, long headAtStart, long switchedAtPosition,
                         long appendedDuringRebuild, long finalPosition) {
    }

    private ProjectionRebuild() {
    }

    /**
     * Runs a rebuild.
     *
     * @param store        the event store
     * @param target       the read model to switch
     * @param batchSize    events per batch
     * @param switchWithin stop reading batches once at most this many events are left
     * @param afterBatch   called after every batch (live traffic in tests and the load test)
     * @return what happened
     */
    public static Result run(EventStore store, SwitchableReadModel target, int batchSize, long switchWithin,
                             Runnable afterBatch) {
        Objects.requireNonNull(afterBatch, "afterBatch");
        AccountSummaryProjection fresh = new AccountSummaryProjection(store);
        long headAtStart = store.headPosition();
        int batches = 0;
        long replayed = 0;
        while (true) {
            List<StoredEvent> batch = store.readAll(fresh.lastPosition(), batchSize);
            batch.forEach(fresh::accept);
            replayed += batch.size();
            batches++;
            afterBatch.run();
            if (batch.isEmpty() || store.headPosition() - fresh.lastPosition() <= switchWithin) {
                break;
            }
        }
        target.switchTo(fresh);
        long switchedAt = fresh.lastPosition();
        return new Result(batches, replayed, headAtStart, switchedAt, store.headPosition() - headAtStart,
                fresh.lastPosition());
    }
}
