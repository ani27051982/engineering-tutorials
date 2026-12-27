// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

/**
 * What a seat looks like to a buyer at one moment.
 *
 * @author Animesh Kumar Dubey
 */
public enum SeatStatus {
    /** Nobody holds it and it is not sold. */
    FREE,
    /** Somebody holds it until the hold expires or is confirmed or released. */
    HELD,
    /** Sold, until the booking is cancelled. */
    SOLD
}
