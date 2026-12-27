package com.tutorials.outbox.outbox;

import java.util.List;

/**
 * A snapshot of the outbox, behind {@code GET /outbox/stats} and the gauges. The table fills
 * it; in CDC mode, where the table is empty, {@code SlotBacklog} replaces the pending part with
 * the events waiting in the log.
 *
 * @param pendingPerPartition pending rows per partition
 * @param rowsPerPartition    all rows per partition (sent rows wait for the cleanup job)
 * @param pending             pending rows in total
 * @param sentNotDeleted      sent rows not yet deleted (what makes claim scans slow)
 * @param deadLettered        rows in {@code outbox_dlq}
 * @param oldestPendingAgeMs  age of the oldest pending row (0 if none): the alert metric
 * @author Animesh Kumar Dubey
 */
public record OutboxStats(List<Long> pendingPerPartition, List<Long> rowsPerPartition, long pending,
                          long sentNotDeleted, long deadLettered, long oldestPendingAgeMs) {
}
