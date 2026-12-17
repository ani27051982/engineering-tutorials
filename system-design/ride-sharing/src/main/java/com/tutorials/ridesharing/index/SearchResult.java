package com.tutorials.ridesharing.index;

import java.util.List;

/**
 * The answer to a nearest-k query, with the work it took.
 *
 * @param drivers       nearest first (ties broken by driver id)
 * @param rings         how many rings of cells around the query cell were searched
 *                      (ring 0 is the query cell alone, ring 1 adds its 8 neighbours)
 * @param cellsScanned  how many cells were looked up
 *
 * @author Animesh Kumar Dubey
 */
public record SearchResult(List<NearbyDriver> drivers, int rings, int cellsScanned) {
}
