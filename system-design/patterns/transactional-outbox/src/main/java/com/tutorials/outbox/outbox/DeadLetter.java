package com.tutorials.outbox.outbox;

/**
 * A row of the {@code outbox_dlq} table: an event the broker refused for good (for example
 * too large), kept for an operator to fix and replay.
 *
 * @param event  the event as it was
 * @param reason the broker's error
 * @param atMs   when it was moved
 * @author Animesh Kumar Dubey
 */
public record DeadLetter(OutboxEvent event, String reason, long atMs) {
}
