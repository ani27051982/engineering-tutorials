package com.tutorials.ridesharing.pricing;

/**
 * Supply, demand and the resulting multiplier of one cell at one moment.
 *
 * @param cell         the geohash cell
 * @param demand       ride requests in the cell during the demand window
 * @param supply       available drivers in the cell now
 * @param surgePercent the multiplier in percent (100 = none)
 *
 * @author Animesh Kumar Dubey
 */
public record SurgeSnapshot(String cell, long demand, long supply, long surgePercent) {
}
