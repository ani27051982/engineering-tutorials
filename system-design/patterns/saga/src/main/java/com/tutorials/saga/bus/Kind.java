package com.tutorials.saga.bus;

/**
 * Every message type on the bus.
 *
 * <p>Orchestration uses commands (to one participant) and {@link #REPLY}; choreography
 * uses events (published to every subscriber of the event's topic). The same three
 * participants handle both.
 *
 * @author Animesh Kumar Dubey
 */
public enum Kind {
    /** Command: reserve stock for a saga. */
    RESERVE_INVENTORY,
    /** Command: charge the card (the pivot). */
    CHARGE_PAYMENT,
    /** Command: book the shipment. */
    BOOK_SHIPPING,
    /** Command: turn the pending reservation into a sale. */
    COMMIT_RESERVATION,
    /** Command: release the reservation (compensation). */
    RELEASE_INVENTORY,
    /** A participant's answer to a command. */
    REPLY,
    /** Event: the order service created a PENDING order. */
    ORDER_CREATED,
    /** Event: stock reserved. */
    INVENTORY_RESERVED,
    /** Event: out of stock. */
    INVENTORY_REJECTED,
    /** Event: card charged. */
    PAYMENT_CHARGED,
    /** Event: card declined. */
    PAYMENT_DECLINED,
    /** Event: reservation released (after a decline). */
    INVENTORY_RELEASED,
    /** Event: shipment booked. */
    SHIPPING_BOOKED,
    /** Event: reservation committed; the saga is complete. */
    RESERVATION_COMMITTED;

    /** @return true for commands */
    public boolean isCommand() {
        return ordinal() <= RELEASE_INVENTORY.ordinal();
    }

    /** @return true for choreography events */
    public boolean isEvent() {
        return ordinal() >= ORDER_CREATED.ordinal();
    }
}
