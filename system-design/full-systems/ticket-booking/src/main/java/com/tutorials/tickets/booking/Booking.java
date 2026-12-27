// Author: Animesh Kumar Dubey
package com.tutorials.tickets.booking;

import java.util.ArrayList;
import java.util.List;

/**
 * One booking (table {@code bookings}, sharded by the show's city):
 * <pre>
 * bookings (booking_id K, user_id I(user_id, created_at), show_id, city_id, seat_ids,
 *           seat_versions, hold_token, amount_minor, status, charge_id, created_at,
 *           UNIQUE (user_id, idempotency_key))
 * </pre>
 * The seat ids are stored on the booking, not only in the hold, so a hold lost in a crash
 * can still be confirmed (or refunded) from the booking alone. The versions are those of the
 * seat rows after the sale: a cancel frees a seat only while its row still has that version.
 *
 * <p>Mutable; guarded by its own monitor in {@link BookingService}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Booking {

    /**
     * A ticket of the booking.
     *
     * @param ticketId ticket id
     * @param seatId   seat
     * @param qr       the signed QR payload
     */
    public record Ticket(String ticketId, String seatId, String qr) {
    }

    final String id;
    final String userId;
    final String showId;
    final String cityId;
    final List<String> seatIds;
    final String holdToken;
    final long amountMinor;
    final String idempotencyKey;
    final long createdAt;
    BookingStatus status = BookingStatus.PENDING_PAYMENT;
    String chargeId;
    String reason;
    long endedAt = -1;
    int paymentAttempts;
    int confirmAttempts;
    boolean seatsSold;
    List<Long> seatVersions = List.of();
    /** While CANCELLING: the step to run next. */
    BookingService.Next cancelStep = BookingService.Next.DONE;
    boolean cancelledByCustomer;
    boolean usedAtGate;
    long lastStepAt;
    final List<Ticket> tickets = new ArrayList<>();
    final List<String> history = new ArrayList<>();

    Booking(String id, String userId, String showId, String cityId, List<String> seatIds, String holdToken,
            long amountMinor, String idempotencyKey, long createdAt) {
        this.id = id;
        this.userId = userId;
        this.showId = showId;
        this.cityId = cityId;
        this.seatIds = List.copyOf(seatIds);
        this.holdToken = holdToken;
        this.amountMinor = amountMinor;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = createdAt;
    }

    /** @return booking id */
    public String id() {
        return id;
    }

    /** @return buyer */
    public String userId() {
        return userId;
    }

    /** @return show */
    public String showId() {
        return showId;
    }

    /** @return the show's city (the shard key) */
    public String cityId() {
        return cityId;
    }

    /** @return seats */
    public List<String> seatIds() {
        return seatIds;
    }

    /** @return the hold token the booking was started with */
    public String holdToken() {
        return holdToken;
    }

    /** @return amount in minor units */
    public long amountMinor() {
        return amountMinor;
    }

    /** @return the client's idempotency key */
    public String idempotencyKey() {
        return idempotencyKey;
    }

    /** @return status */
    public synchronized BookingStatus status() {
        return status;
    }

    /** @return charge id once charged */
    public synchronized String chargeId() {
        return chargeId;
    }

    /** @return why it ended the way it did (null when confirmed) */
    public synchronized String reason() {
        return reason;
    }

    /** @return creation time, microseconds */
    public long createdAt() {
        return createdAt;
    }

    /** @return end time, microseconds, or -1 */
    public synchronized long endedAt() {
        return endedAt;
    }

    /** @return payment requests sent */
    public synchronized int paymentAttempts() {
        return paymentAttempts;
    }

    /** @return the tickets (empty until confirmed) */
    public synchronized List<Ticket> tickets() {
        return List.copyOf(tickets);
    }

    /** @return the timeline, one line per step */
    public synchronized List<String> history() {
        return List.copyOf(history);
    }

    /** @return when something last happened to it, microseconds */
    synchronized long lastStepAt() {
        return lastStepAt;
    }

    synchronized void touch(long now) {
        lastStepAt = now;
    }

    synchronized void log(long now, String what) {
        lastStepAt = now;
        history.add(String.format(java.util.Locale.ROOT, "%10.3f s  %s", now / 1e6, what));
    }
}
