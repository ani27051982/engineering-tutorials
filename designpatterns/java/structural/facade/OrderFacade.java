package structural.facade;

/**
 * One simple entry point over three subsystems: the Facade pattern.
 *
 * <p>Without the facade every caller (web controller, CLI, batch job) would have to know that an
 * order means "reserve stock, then charge, then ship, and undo in reverse if a later step fails".
 * The facade owns that sequence; callers make one call. The subsystems stay public, so advanced
 * callers can still use them directly: a facade simplifies, it does not hide by force.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderFacade {

    private final Inventory inventory;
    private final PaymentService payments;
    private final ShippingService shipping;
    private int nextOrder = 1;

    /**
     * Creates the facade over existing subsystems (injected, so tests can inspect them).
     *
     * @param inventory stock subsystem
     * @param payments payment subsystem
     * @param shipping shipping subsystem
     */
    public OrderFacade(Inventory inventory, PaymentService payments, ShippingService shipping) {
        this.inventory = inventory;
        this.payments = payments;
        this.shipping = shipping;
    }

    /**
     * Places an order: reserve stock, charge the customer, book shipping.
     *
     * @param customerId who orders
     * @param sku product code
     * @param quantity units, positive
     * @param unitPriceCents price per unit in cents
     * @param address delivery address
     * @return the receipt
     * @throws OrderFailedException if any step fails; earlier steps have been undone
     */
    public OrderReceipt placeOrder(String customerId, String sku, int quantity, long unitPriceCents, String address) {
        String orderId = "order-" + nextOrder++;
        long total = Math.multiplyExact(unitPriceCents, (long) quantity);
        try {
            inventory.reserve(sku, quantity);
        } catch (RuntimeException e) {
            throw new OrderFailedException("could not reserve stock for " + orderId, e);
        }
        String txId;
        try {
            txId = payments.charge(customerId, total);
        } catch (RuntimeException e) {
            inventory.release(sku, quantity); // undo step 1
            throw new OrderFailedException("payment failed for " + orderId, e);
        }
        try {
            String tracking = shipping.ship(orderId, address);
            return new OrderReceipt(orderId, txId, tracking, total);
        } catch (RuntimeException e) {
            payments.refund(txId); // undo step 2, then step 1: reverse order
            inventory.release(sku, quantity);
            throw new OrderFailedException("shipping failed for " + orderId, e);
        }
    }
}
