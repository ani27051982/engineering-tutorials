package com.tutorials.eventsourcing.serialization;

import java.util.Objects;

/**
 * An event as bytes on disk: its type name, the schema version it was written with and
 * the JSON payload. Stored events are never rewritten, so a store that has run for years
 * holds every schema version that ever existed.
 *
 * @param type          stable type name, for example {@code MoneyDeposited}
 * @param schemaVersion the version of the payload's shape, starting at 1
 * @param json          the payload
 *
 * @author Animesh Kumar Dubey
 */
public record SerializedEvent(String type, int schemaVersion, String json) {
    /** Validates the fields. */
    public SerializedEvent {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(json, "json");
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schema versions start at 1");
        }
    }
}
