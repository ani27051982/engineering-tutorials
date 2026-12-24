package com.tutorials.changelog.invalidation;

import com.tutorials.changelog.db.Change;
import java.util.ArrayList;
import java.util.List;

/**
 * A delete that waits in a node's queue. Several changes of one key that are read before the
 * packet leaves become one delete with the highest version, and all of their log records stay
 * open until that delete is acknowledged.
 *
 * @author Animesh Kumar Dubey
 */
final class QueuedDelete {

    final String key;
    final long queuedAt;
    final List<Change> changes = new ArrayList<>();
    private long version;

    QueuedDelete(String key, long queuedAt) {
        this.key = key;
        this.queuedAt = queuedAt;
    }

    void add(Change change) {
        changes.add(change);
        version = Math.max(version, change.version());
    }

    long version() {
        return version;
    }
}
