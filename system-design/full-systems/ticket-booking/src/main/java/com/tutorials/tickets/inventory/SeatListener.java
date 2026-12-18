// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

/**
 * Receives every change of a seat's status, in order per show, with the show's version
 * after the change. The seat map's delta feed is built from these.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface SeatListener {

    /**
     * @param showId    the show
     * @param seatIndex the seat's index in the screen
     * @param status    its new status
     * @param version   the show's version after the change (one per change)
     * @param now       when it changed, microseconds
     */
    void onChange(String showId, int seatIndex, SeatStatus status, long version, long now);
}
