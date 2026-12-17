package com.tutorials.eventsourcing.serialization;

import java.util.Map;

/**
 * Turns the payload of one event type from schema version {@code fromVersion} into
 * {@code fromVersion + 1}. Upcasters run on read, every time an old event is loaded;
 * the stored bytes stay as they were.
 *
 * <p>Each upcaster knows only two adjacent versions, and the serializer chains them:
 * a v1 event becomes v2, then v3. Adding version 4 later means writing one new
 * upcaster, not touching the old ones.
 *
 * @author Animesh Kumar Dubey
 */
public interface Upcaster {

    /** @return the event type this upcaster applies to */
    String type();

    /** @return the version it reads; it produces {@code fromVersion() + 1} */
    int fromVersion();

    /**
     * @param payload fields of a {@code fromVersion} payload
     * @return fields of the next version
     */
    Map<String, Object> upcast(Map<String, Object> payload);
}
