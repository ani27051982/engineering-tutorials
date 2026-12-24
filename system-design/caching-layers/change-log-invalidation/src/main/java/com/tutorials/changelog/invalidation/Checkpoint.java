package com.tutorials.changelog.invalidation;

import java.util.List;
import java.util.Map;

/**
 * Everything the invalidator must still know after a crash. It is written in one step: a position
 * that moves past a delete which waits for a dead node is only right if that waiting delete is
 * saved with it.
 *
 * @param positions   per log partition, the first position that is not settled yet
 * @param hints       per dead node, the deletes it still has to get (key to version)
 * @param flushes     per dead node, the version below which all of its entries must go
 * @param lastVersion highest commit version read from the log
 * @author Animesh Kumar Dubey
 */
public record Checkpoint(List<Long> positions, Map<String, Map<String, Long>> hints, Map<String, Long> flushes,
                         long lastVersion) {
}
