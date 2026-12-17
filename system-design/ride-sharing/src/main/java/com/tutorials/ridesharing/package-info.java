/**
 * Ride sharing, taught as five small pieces that together dispatch a car.
 *
 * <p>The five worked examples:
 * <ol>
 *   <li>{@link com.tutorials.ridesharing.geo} - geohash encoding, decoding and the 8
 *       neighbouring cells ({@code Geohash}), and an integer distance approximation
 *       ({@code Distance});</li>
 *   <li>{@link com.tutorials.ridesharing.index} - driver locations bucketed by geohash
 *       cell with a ring-by-ring nearest-k search ({@code DriverIndex});</li>
 *   <li>{@link com.tutorials.ridesharing.dispatch} - matching a rider to the nearest
 *       available driver with an ETA and an atomic reservation ({@code Dispatcher},
 *       {@code DriverRegistry}, {@code EtaEstimator});</li>
 *   <li>{@link com.tutorials.ridesharing.trip} - the trip state machine (requested,
 *       matched, arrived, in progress, completed, cancelled);</li>
 *   <li>{@link com.tutorials.ridesharing.pricing} - surge pricing per cell from supply and
 *       demand, and the upfront fare.</li>
 * </ol>
 * {@link com.tutorials.ridesharing.RideService} wires them together and
 * {@link com.tutorials.ridesharing.http} serves them over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.ridesharing;
