package unit.microservices.databaseperservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import microservices.databaseperservice.CreditLimitExceededException;
import microservices.databaseperservice.CustomerService;
import microservices.databaseperservice.Order;
import microservices.databaseperservice.OrderService;
import microservices.databaseperservice.OrderStatus;
import microservices.databaseperservice.SharedDatabase;
import microservices.databaseperservice.SharedDatabaseOrderService;
import microservices.databaseperservice.UnknownCustomerException;
import microservices.databaseperservice.UnknownOrderException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for DatabasePerService.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabasePerServiceTest {

    private final CustomerService customers = new CustomerService();
    private final OrderService orders = new OrderService(customers);

    @Test
    void placeOrderReservesCreditThroughTheCustomerApi() {
        customers.registerCustomer("c1", 10_000);
        Order order = orders.placeOrder("o1", "c1", 6_000);
        assertEquals(new Order("o1", "c1", 6_000, OrderStatus.PLACED), order);
        assertEquals(4_000, customers.availableCredit("c1"));
    }

    @Test
    void reservingExactlyTheAvailableCreditIsAllowed() {
        customers.registerCustomer("c1", 5_000);
        orders.placeOrder("o1", "c1", 5_000);
        assertEquals(0, customers.availableCredit("c1"));
    }

    @Test
    void creditExceededStoresNothing() {
        customers.registerCustomer("c1", 5_000);
        orders.placeOrder("o1", "c1", 3_000);
        assertThrows(CreditLimitExceededException.class, () -> orders.placeOrder("o2", "c1", 2_001));
        assertTrue(orders.getOrder("o2").isEmpty());
        assertEquals(2_000, customers.availableCredit("c1"));
    }

    @Test
    void unknownCustomerIsRejected() {
        assertThrows(UnknownCustomerException.class, () -> orders.placeOrder("o1", "ghost", 100));
        assertThrows(UnknownOrderException.class, () -> orders.orderStatus("o1"));
        assertThrows(UnknownCustomerException.class, () -> customers.availableCredit("ghost"));
    }

    @Test
    void cancelReleasesCreditOnce() {
        customers.registerCustomer("c1", 5_000);
        orders.placeOrder("o1", "c1", 5_000);
        orders.cancelOrder("o1");
        assertEquals(OrderStatus.CANCELLED, orders.orderStatus("o1"));
        assertEquals(5_000, customers.availableCredit("c1"));
        assertThrows(IllegalStateException.class, () -> orders.cancelOrder("o1"));
        assertThrows(UnknownOrderException.class, () -> orders.cancelOrder("nope"));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> customers.registerCustomer("c1", -1));
        customers.registerCustomer("c1", 0);
        assertThrows(IllegalArgumentException.class, () -> customers.registerCustomer("c1", 10));
        assertThrows(IllegalArgumentException.class, () -> orders.placeOrder("o1", "c1", 0));
        assertThrows(IllegalArgumentException.class, () -> orders.placeOrder("o1", "c1", -1));
        assertThrows(CreditLimitExceededException.class, () -> orders.placeOrder("o1", "c1", 1));
    }

    @Test
    void orderIdsStayUniqueAfterCancel() {
        customers.registerCustomer("c1", 1_000);
        orders.placeOrder("o1", "c1", 100);
        orders.cancelOrder("o1");
        assertThrows(IllegalArgumentException.class, () -> orders.placeOrder("o1", "c1", 100));
    }

    @Test
    void reservationRulesOnTheCustomerApi() {
        customers.registerCustomer("c1", 1_000);
        customers.reserveCredit("c1", "r1", 600);
        assertThrows(IllegalArgumentException.class, () -> customers.reserveCredit("c1", "r1", 1));
        assertThrows(IllegalArgumentException.class, () -> customers.reserveCredit("c1", "r2", 0));
        assertThrows(CreditLimitExceededException.class, () -> customers.reserveCredit("c1", "r2", 401));
        assertTrue(customers.releaseCredit("c1", "r1"));
        assertFalse(customers.releaseCredit("c1", "r1"));
        assertThrows(UnknownCustomerException.class, () -> customers.releaseCredit("ghost", "r1"));
    }

    @Test
    void sharedDatabaseLetsTheOrderServiceOverCommit() {
        SharedDatabase db = new SharedDatabase();
        db.customers().put("c1", new SharedDatabase.CustomerRow(10_000));
        SharedDatabaseOrderService service = new SharedDatabaseOrderService(db);
        service.placeOrder("o1", "c1", 6_000);
        assertFalse(db.overCommitted("c1"));
        service.placeOrder("o2", "c1", 6_000);
        assertTrue(db.overCommitted("c1"));
        assertThrows(CreditLimitExceededException.class, () -> service.placeOrder("o3", "c1", 10_001));
    }
}
