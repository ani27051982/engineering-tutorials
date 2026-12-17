package unit.structural.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.facade.Inventory;
import structural.facade.OrderFacade;
import structural.facade.OrderFailedException;
import structural.facade.OrderReceipt;
import structural.facade.OutOfStockException;
import structural.facade.PaymentDeclinedException;
import structural.facade.PaymentService;
import structural.facade.ShippingService;

/**
 * Unit tests for OrderFacade.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OrderFacadeTest {

    private Inventory inventory;
    private PaymentService payments;
    private ShippingService shipping;
    private OrderFacade facade;

    @BeforeEach
    void setUp() {
        inventory = new Inventory();
        inventory.addStock("BOOK", 5);
        payments = new PaymentService();
        shipping = new ShippingService();
        facade = new OrderFacade(inventory, payments, shipping);
    }

    @Test
    void happyPathTouchesAllThreeSubsystems() {
        OrderReceipt r = facade.placeOrder("ann", "BOOK", 2, 1500, "1 Main St");
        assertEquals(new OrderReceipt("order-1", "tx-1", "TRK-1", 3000), r);
        assertEquals(3, inventory.available("BOOK"));
        assertEquals(3000, payments.totalChargedCents());
        assertEquals(1, shipping.shipmentCount());
    }

    @Test
    void outOfStockFailsBeforeCharging() {
        OrderFailedException e = assertThrows(OrderFailedException.class,
                () -> facade.placeOrder("ann", "BOOK", 9, 1500, "1 Main St"));
        assertInstanceOf(OutOfStockException.class, e.getCause());
        assertEquals(5, inventory.available("BOOK"));
        assertEquals(0, payments.totalChargedCents());
    }

    @Test
    void declinedPaymentReleasesStock() {
        payments.declineCustomer("bob");
        OrderFailedException e = assertThrows(OrderFailedException.class,
                () -> facade.placeOrder("bob", "BOOK", 2, 1500, "1 Main St"));
        assertInstanceOf(PaymentDeclinedException.class, e.getCause());
        assertEquals(5, inventory.available("BOOK"));
    }

    @Test
    void shippingFailureRefundsAndReleases() {
        assertThrows(OrderFailedException.class, () -> facade.placeOrder("ann", "BOOK", 2, 1500, " "));
        assertEquals(5, inventory.available("BOOK"));
        assertEquals(0, payments.totalChargedCents());
        assertEquals(0, shipping.shipmentCount());
    }

    @Test
    void subsystemsValidateInput() {
        assertThrows(IllegalArgumentException.class, () -> inventory.reserve("BOOK", 0));
        assertThrows(PaymentDeclinedException.class, () -> payments.charge("ann", 0));
        assertEquals(false, payments.refund("tx-404"));
    }
}
