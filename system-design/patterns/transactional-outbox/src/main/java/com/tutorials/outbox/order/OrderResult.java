package com.tutorials.outbox.order;

import com.tutorials.outbox.outbox.OutboxEvent;

/**
 * What a write returned.
 *
 * @param order    the order after the write
 * @param event    the event written with it (null for a replay)
 * @param replayed true if this repeated an earlier identical create
 * @author Animesh Kumar Dubey
 */
public record OrderResult(Order order, OutboxEvent event, boolean replayed) {
}
