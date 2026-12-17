package com.tutorials.outbox.order;

/**
 * The business row: an order. {@code version} is also the aggregate sequence number of the
 * last event written for it (1 for {@code OrderCreated}, then +1 per status change).
 *
 * @param orderId     order id (the aggregate id)
 * @param customerId  customer
 * @param amountCents amount in cents
 * @param status      NEW, PAID, SHIPPED or CANCELLED
 * @param version     1, 2, 3, ...
 * @author Animesh Kumar Dubey
 */
public record Order(String orderId, String customerId, long amountCents, String status, long version) {

    /**
     * @param next the requested status
     * @return true if the status may change to {@code next}
     */
    public boolean canMoveTo(String next) {
        return switch (status) {
            case "NEW" -> next.equals("PAID") || next.equals("CANCELLED");
            case "PAID" -> next.equals("SHIPPED") || next.equals("CANCELLED");
            default -> false;
        };
    }
}
