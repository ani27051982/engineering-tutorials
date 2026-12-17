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
 *   <li>When the new projection is within {@code switchWithin} events of the head,
 *       switch the {@link SwitchableReadModel} to it, then catch up the last few events.
 *       Live events delivered to the new projection after the switch may overlap or
 *       leave a gap; its duplicate and gap checks handle both.</li>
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
     * @param eventsReplayed        events applied to the new projection before the switch
     * @param headAtStart           store head when the rebuild started
     * @param switchedAtPosition    new projection's position at the switch
     * @param appendedDuringRebuild events written by live traffic while it ran
     * @param finalPosition         new projection's position after the final catch-up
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
     * @param switchWithin switch once at most this many events are left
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
        long switchedAt = fresh.lastPosition();
        target.switchTo(fresh);
        fresh.catchUp();
        return new Result(batches, replayed, headAtStart, switchedAt, store.headPosition() - headAtStart,
                fresh.lastPosition());
    }
}
