// Author: Animesh Kumar Dubey
package com.tutorials.tickets.tickets;

/**
 * Turns a sold seat into the text of its QR code. {@link TicketSigner} signs it with
 * Ed25519 (about half a millisecond per ticket on one core with the JDK's implementation);
 * the large simulations use {@link #unsigned} because the signature is not what they
 * measure.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface TicketIssuer {

    /**
     * @param ticketId  ticket id
     * @param showId    show
     * @param seatId    seat
     * @param bookingId booking
     * @param notBefore first second it admits (epoch seconds)
     * @param notAfter  last second it admits (epoch seconds)
     * @return the QR text
     */
    String sign(String ticketId, String showId, String seatId, String bookingId, long notBefore, long notAfter);

    /** @return an issuer that writes the payload with no signature (simulations only) */
    static TicketIssuer unsigned() {
        return (t, show, seat, b, nb, na) -> "unsigned|" + t;
    }
}
