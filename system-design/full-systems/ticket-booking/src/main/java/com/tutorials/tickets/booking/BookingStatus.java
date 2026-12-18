// Author: Animesh Kumar Dubey
package com.tutorials.tickets.booking;

/**
 * States of a booking. The first two are in flight; the rest are final.
 *
 * @author Animesh Kumar Dubey
 */
public enum BookingStatus {
    /** Hold checked, booking row written, payment in progress. */
    PENDING_PAYMENT,
    /** Charged; the seats are being confirmed and the tickets issued (after the pivot). */
    PAID,
    /** Seats sold, tickets issued. */
    CONFIRMED,
    /** The bank declined the card; the hold was released. */
    PAYMENT_DECLINED,
    /** The payment never got a definite answer; any charge was voided and the hold released. */
    PAYMENT_FAILED,
    /** Charged, but the seats were no longer ours (the hold expired and they were sold): refunded. */
    REFUNDED;

    /** @return true for a final state */
    public boolean terminal() {
        return this != PENDING_PAYMENT && this != PAID;
    }
}
