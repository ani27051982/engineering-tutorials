package com.tutorials.changelog.invalidation;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the invalidator knows about one cache node: deletes waiting for a packet, and, while the
 * node is away, the hints it must get before it may serve again.
 *
 * @author Animesh Kumar Dubey
 */
final class NodeQueue {

    /** Deletes for the next packets, oldest first. */
    final LinkedHashMap<String, QueuedDelete> waiting = new LinkedHashMap<>();
    /** Deletes missed while the node was away: key to highest version. */
    final Map<String, Long> hints = new LinkedHashMap<>();
    /** Entries older than this must be flushed when the node is back; 0 when no flush is due. */
    long flushVersion;
    /** The bound on hints was passed, so new hints are not kept. */
    boolean overflowed;
    /** The node did not take a packet. */
    boolean down;
    /** Log positions that must be settled before the node opens; null when it is not catching up. */
    long[] openAfter;
    /** Which return of the node {@link #openAfter} belongs to. */
    long returns;
    /** A packet of hints is on its way. */
    boolean hintsInFlight;
}
