// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

/**
 * A cinema or a stadium.
 *
 * @param id     venue id
 * @param cityId city it is in
 * @param name   display name
 * @author Animesh Kumar Dubey
 */
public record Venue(String id, String cityId, String name) {
}
