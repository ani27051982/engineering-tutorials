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

    /**
     * Runnable demo of the Facade lesson: one {@code placeOrder} call reserves stock, charges the
     * customer and ships; when a later step fails, the facade undoes the earlier ones (released
     * stock, refund) before reporting the failure.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=structural.facade.OrderFacade}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Facade: OrderFacade ==");
        Inventory inventory = new Inventory();
        PaymentService payments = new PaymentService();
        ShippingService shipping = new ShippingService();
        inventory.addStock("BOOK", 5);
        OrderFacade shop = new OrderFacade(inventory, payments, shipping);
        System.out.println("stock BOOK=5");

        OrderReceipt receipt = shop.placeOrder("ann", "BOOK", 2, 1500, "1 Main St");
        System.out.println("placeOrder(ann, BOOK x2 @1500, 1 Main St) -> " + receipt);
        System.out.println("  stock BOOK=" + inventory.available("BOOK") + ", charged " + payments.totalChargedCents()
                + " cents, shipments " + shipping.shipmentCount());

        try {
            shop.placeOrder("bob", "BOOK", 10, 1500, "2 Side St");
        } catch (OrderFailedException e) {
            System.out.println("placeOrder(bob, BOOK x10) -> error: " + e.getMessage() + " (cause: "
                    + e.getCause().getMessage() + ")");
        }
        payments.declineCustomer("eve");
        try {
            shop.placeOrder("eve", "BOOK", 1, 1500, "3 High St");
        } catch (OrderFailedException e) {
            // The stock reserved before the charge was released again.
            System.out.println("placeOrder(eve, declined card) -> error: " + e.getMessage() + " (cause: "
                    + e.getCause().getMessage() + "); stock BOOK still " + inventory.available("BOOK"));
        }
        try {
            shop.placeOrder("dan", "BOOK", 1, 1500, " ");
        } catch (OrderFailedException e) {
            // Shipping failed last, so the facade refunded the charge and released the stock.
            System.out.println("placeOrder(dan, blank address) -> error: " + e.getMessage()
                    + "; stock BOOK " + inventory.available("BOOK") + ", net charged " + payments.totalChargedCents());
        }
    }
}
