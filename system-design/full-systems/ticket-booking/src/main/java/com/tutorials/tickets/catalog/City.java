// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

/**
 * A city: the top level of the catalogue and the key bookings are sharded by.
 *
 * @param id     short id, for example {@code MUM}
 * @param name   display name
 * @param region data region that owns the city's bookings shard
 * @author Animesh Kumar Dubey
 */
public record City(String id, String name, String region) {
}
