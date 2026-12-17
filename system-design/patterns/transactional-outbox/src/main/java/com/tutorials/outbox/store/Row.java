package com.tutorials.outbox.store;

/**
 * A stored row: an immutable value and its version (1 after the insert, +1 per update).
 *
 * @param value   the row (a record in this lesson, so rows are never mutated in place)
 * @param version the version, used for optimistic concurrency
 * @author Animesh Kumar Dubey
 */
public record Row(Object value, long version) {
}
