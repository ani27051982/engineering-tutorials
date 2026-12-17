package com.tutorials.ridesharing.dispatch;

/**
 * A successful match: the driver reserved for a trip and how it was found.
 *
 * @param driverId        the reserved driver
 * @param distanceMetres  straight-line distance from the driver to the pickup
 * @param etaSeconds      estimated time to reach the pickup
 * @param rings           rings of cells the search needed
 * @param cellsScanned    cells the search looked up
 * @param reserveAttempts candidates tried; more than 1 means a nearer driver was taken
 *                        by someone else between the search and the reservation
 *
 * @author Animesh Kumar Dubey
 */
public record Match(String driverId, long distanceMetres, long etaSeconds, int rings, int cellsScanned,
                   int reserveAttempts) {
}
