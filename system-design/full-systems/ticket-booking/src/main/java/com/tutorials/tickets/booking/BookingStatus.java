// Author: Animesh Kumar Dubey
package com.tutorials.tickets.booking;

/**
 * States of a booking. PENDING_PAYMENT, PAID and CANCELLING are in flight: the background job
 * carries them on to a final state. CONFIRMED is where a booking rests until somebody cancels it.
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
    /**
     * Being taken back: tickets revoked, then the money refunded, then the seats freed. Written
     * before the first of these steps, so that a cancel that breaks off is finished later.
     */
    CANCELLING,
    /** The bank declined the card; the hold was released. */
    PAYMENT_DECLINED,
    /** The payment never got a definite answer; any charge was voided and the hold released. */
    PAYMENT_FAILED,
    /** Refunded: the seats were no longer ours after the payment, or the customer cancelled. */
    REFUNDED;

    /** @return true when nothing is left to do */
    public boolean terminal() {
        return this != PENDING_PAYMENT && this != PAID && this != CANCELLING;
    }
}
