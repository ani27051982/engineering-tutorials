// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

/**
 * One show: an event (a movie, a concert) on a screen at a time. The show id is the
 * partition key of everything that changes during a sale (holds, the seat map, the
 * waiting room); the city id is the partition key of bookings and of the catalogue.
 *
 * @param id             show id, for example {@code shw-mum-1}
 * @param eventId        the movie or event
 * @param title          display title
 * @param cityId         city of the venue
 * @param venueId        venue
 * @param screenId       screen (its layout is the seat map)
 * @param startsAtEpochS start time, seconds since the epoch
 * @param hot            true for an on-sale the platform expects to be mobbed: it gets a
 *                       waiting room and its own hold node
 * @author Animesh Kumar Dubey
 */
public record Show(String id, String eventId, String title, String cityId, String venueId, String screenId,
                   long startsAtEpochS, boolean hot) {
}
