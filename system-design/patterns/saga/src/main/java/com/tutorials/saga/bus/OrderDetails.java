package com.tutorials.saga.bus;

/**
 * The order data a saga carries in its messages. Participants never read the order
 * service's database; what they need travels with the command or event.
 *
 * @param orderId     order id, also the partition key
 * @param sku         product
 * @param qty         units
 * @param amountMinor price in cents
 * @param card        card token ({@code tok_decline} is always declined)
 * @param address     shipping address ({@code nowhere} can never be booked: a poison saga)
 * @author Animesh Kumar Dubey
 */
public record OrderDetails(String orderId, String sku, int qty, long amountMinor, String card, String address) {

    /**
     * Validates the details.
     *
     * @param orderId     order id
     * @param sku         product
     * @param qty         units, at least 1
     * @param amountMinor price, at least 0
     * @param card        card token
     * @param address     address
     */
    public OrderDetails {
        if (orderId == null || orderId.isBlank() || sku == null || sku.isBlank() || qty < 1 || amountMinor < 0) {
            throw new IllegalArgumentException("orderId and sku are required, qty >= 1, amountMinor >= 0");
        }
        card = card == null ? "tok_ok" : card;
        address = address == null ? "1 Main St" : address;
    }
}
