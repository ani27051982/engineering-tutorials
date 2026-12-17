package unit.behavioral.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.state.InvalidTransitionException;
import behavioral.state.Order;
import behavioral.state.OrderState;
import behavioral.state.OrderStatus;
import behavioral.state.PaidState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OrderTest {

    @Test
    void startsNewAndFollowsTheHappyPath() {
        Order order = new Order("o1");
        assertEquals(OrderStatus.NEW, order.status());
        assertEquals(OrderStatus.PAID, order.pay());
        assertEquals(OrderStatus.SHIPPED, order.ship());
        assertEquals(OrderStatus.DELIVERED, order.deliver());
    }

    @Test
    void cancelAllowedFromNewAndPaid() {
        assertEquals(OrderStatus.CANCELLED, new Order("a").cancel());
        Order b = new Order("b");
        b.pay();
        assertEquals(OrderStatus.CANCELLED, b.cancel());
    }

    @Test
    void invalidEventThrowsAndKeepsTheState() {
        Order order = new Order("o1");
        assertThrows(InvalidTransitionException.class, order::ship);
        assertEquals(OrderStatus.NEW, order.status());
        order.pay();
        order.ship();
        assertThrows(InvalidTransitionException.class, order::cancel);
        assertEquals(OrderStatus.SHIPPED, order.status());
    }

    @Test
    void terminalStatesRejectEverything() {
        Order order = new Order("o1");
        order.cancel();
        for (String event : new String[] {"pay", "ship", "deliver", "cancel"}) {
            assertThrows(InvalidTransitionException.class, () -> order.handle(event));
        }
        assertEquals(OrderStatus.CANCELLED, order.status());
    }

    @Test
    void handleDispatchesByNameAndRejectsUnknownEvents() {
        Order order = new Order("o1");
        assertEquals(OrderStatus.PAID, order.handle("pay"));
        assertThrows(IllegalArgumentException.class, () -> order.handle("refund"));
    }

    @Test
    void eachStatusHasOneStateObject() {
        assertEquals(PaidState.INSTANCE, OrderState.of(OrderStatus.PAID));
        Order order = new Order("o1");
        order.restore(OrderStatus.SHIPPED);
        assertEquals(OrderStatus.DELIVERED, order.deliver());
    }
}
