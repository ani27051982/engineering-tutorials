package com.tutorials.changelog.invalidation;

import com.tutorials.changelog.cache.Delete;
import java.util.List;

/**
 * One network packet: deletes for one cache node.
 *
 * @param node    the receiver
 * @param deletes what it must forget
 * @param queued  the queue entries behind them; empty for a packet made from hints
 * @author Animesh Kumar Dubey
 */
public record Packet(String node, List<Delete> deletes, List<QueuedDelete> queued) {

    /** @return true when the packet carries hints saved while the node was away */
    public boolean hinted() {
        return queued.isEmpty();
    }
}
