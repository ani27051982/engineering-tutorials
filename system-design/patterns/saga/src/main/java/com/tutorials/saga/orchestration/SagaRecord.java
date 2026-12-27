package com.tutorials.saga.orchestration;

import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaState;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One saga's state: a row of the saga log (orchestration) or of the order service's
 * tracker (choreography).
 *
 * <p>Mutable, but never shared: the log stores copies and hands out copies, so an
 * orchestrator's cached view and the stored row are different objects, exactly like a
 * process's memory and a database row. That is what lets a paused orchestrator act on a
 * stale view, and lets the fencing token stop it.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaRecord {

    /** History lines kept per saga: a stuck saga retries for days and must not fill the memory. */
    private static final int MAX_HISTORY = 200;
    /** Lines at the start that are never dropped (how the saga got where it is). */
    private static final int KEEP_FIRST = 20;

    /** Saga id, {@code saga-<orderId>}. */
    public String sagaId;
    /** How it is coordinated. */
    public Mode mode;
    /** Partition (hash of the order id). */
    public int partition;
    /** Order data. */
    public OrderDetails order;
    /** Current state. */
    public SagaState state = SagaState.NEW;
    /** Attempts at the current step. */
    public int attempts;
    /** Id of the command in flight (orchestration). */
    public String commandId;
    /** Last event seen (choreography), re-published when the saga makes no progress. */
    public Message lastEvent;
    /** Creation time. */
    public long createdAt;
    /** When the current step started. */
    public long stepStartedAt;
    /** Last write. */
    public long updatedAt;
    /** When it reached a terminal state, or -1. */
    public long endedAt = -1;
    /** Why it was compensated or failed. */
    public String reason;
    /** Flagged by the stuck-saga sweeper. */
    public boolean stuck;
    /** Instance that wrote it last. */
    public String writer;
    /** Fencing token of the last write. */
    public long token;
    /** Writes so far. */
    public long version;
    /** Readable history, or null when tracing is off. */
    public List<String> history;

    /** @return an independent copy */
    public SagaRecord copy() {
        SagaRecord c = new SagaRecord();
        c.sagaId = sagaId;
        c.mode = mode;
        c.partition = partition;
        c.order = order;
        c.state = state;
        c.attempts = attempts;
        c.commandId = commandId;
        c.lastEvent = lastEvent;
        c.createdAt = createdAt;
        c.stepStartedAt = stepStartedAt;
        c.updatedAt = updatedAt;
        c.endedAt = endedAt;
        c.reason = reason;
        c.stuck = stuck;
        c.writer = writer;
        c.token = token;
        c.version = version;
        c.history = history == null ? null : new ArrayList<>(history);
        return c;
    }

    /**
     * Appends a history line if tracing is on. Past {@code MAX_HISTORY} lines the oldest one
     * after the first {@code KEEP_FIRST} is dropped.
     *
     * @param now  time in microseconds
     * @param line what happened
     */
    public void note(long now, String line) {
        if (history != null) {
            if (history.size() >= MAX_HISTORY) {
                history.remove(KEEP_FIRST);
            }
            history.add(String.format(Locale.ROOT, "%9.1f ms  %s", now / 1000.0, line));
        }
    }

    /** @return duration in microseconds, or -1 while running */
    public long durationMicros() {
        return endedAt < 0 ? -1 : endedAt - createdAt;
    }
}
