package com.tutorials.architectures.modules.inventory;

import java.util.Map;
import java.util.Optional;

/**
 * The inventory module's public API. Every mutating call carries a reservation id chosen by
 * the caller (the order id), which makes it idempotent: a retry or a duplicated message
 * returns the first answer instead of reserving twice.
 *
 * @author Animesh Kumar Dubey
 */
public interface InventoryApi {

    /**
     * Sets the units on hand (receiving, seeding).
     *
     * @param sku    the product
     * @param onHand units on hand
     */
    void setStock(String sku, int onHand);

    /**
     * Units that can still be reserved.
     *
     * @param sku the product
     * @return on hand minus reserved
     */
    int available(String sku);

    /**
     * Holds units of every line, all or nothing.
     *
     * @param reservationId caller-chosen id (idempotency key)
     * @param lines         SKU to units
     * @return the answer
     */
    ReserveResult reserve(String reservationId, Map<String, Integer> lines);

    /**
     * Gives held units back (the compensation of {@link #reserve}). Idempotent; releasing an
     * unknown id leaves a tombstone so a late reserve with that id is refused.
     *
     * @param reservationId the id
     * @return true if units were given back by this call
     */
    boolean release(String reservationId);

    /**
     * Turns held units into sold units.
     *
     * @param reservationId the id
     * @return true if committed by this call (false if already committed)
     * @throws IllegalStateException if the reservation is not held
     */
    boolean commit(String reservationId);

    /**
     * A reservation's state.
     *
     * @param reservationId the id
     * @return the state, or empty if never seen
     */
    Optional<ReservationState> reservation(String reservationId);
}
