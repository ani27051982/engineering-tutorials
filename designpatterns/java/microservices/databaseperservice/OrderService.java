package microservices.databaseperservice;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Owns orders: the order half of the Database per Service pattern.
 *
 * <p>It holds a reference to the customer <em>service</em>, never to the customer data. The credit
 * rule lives over there; this service only asks.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderService {

    private final CustomerService customers;
    private final Map<String, Order> orders = new LinkedHashMap<>(); // this service's own store

    /**
     * Creates the service.
     *
     * @param customers the only way to reach customer data
     */
    public OrderService(CustomerService customers) {
        this.customers = customers;
    }

    /**
     * Reserves credit for the order and stores it as {@link OrderStatus#PLACED}.
     *
     * @param orderId order id, unique for ever (also after a cancel)
     * @param customerId customer id
     * @param amountCents amount in cents
     * @return the stored order
     * @throws IllegalArgumentException if the amount is not positive or the order id is used
     * @throws UnknownCustomerException from the customer service
     * @throws CreditLimitExceededException from the customer service
     */
    public Order placeOrder(String orderId, String customerId, long amountCents) {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (orders.containsKey(orderId)) {
            throw new IllegalArgumentException("order " + orderId + " already exists");
        }
        // Ask first, store second: if the reservation is refused nothing is written here.
        customers.reserveCredit(customerId, orderId, amountCents);
        Order order = new Order(orderId, customerId, amountCents, OrderStatus.PLACED);
        orders.put(orderId, order);
        return order;
    }

    /**
     * Releases the order's credit and marks it {@link OrderStatus#CANCELLED}.
     *
     * @param orderId order id
     * @throws UnknownOrderException if the order does not exist
     * @throws IllegalStateException if the order is not PLACED
     */
    public void cancelOrder(String orderId) {
        Order order = order(orderId);
        if (order.status() != OrderStatus.PLACED) {
            throw new IllegalStateException("order " + orderId + " is " + order.status());
        }
        customers.releaseCredit(order.customerId(), orderId);
        orders.put(orderId, order.withStatus(OrderStatus.CANCELLED));
    }

    /**
     * Status of an order.
     *
     * @param orderId order id
     * @return the status
     * @throws UnknownOrderException if the order does not exist
     */
    public OrderStatus orderStatus(String orderId) {
        return order(orderId).status();
    }

    /**
     * Looks an order up.
     *
     * @param orderId order id
     * @return the order, or empty
     */
    public Optional<Order> getOrder(String orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }

    private Order order(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new UnknownOrderException("unknown order " + orderId);
        }
        return order;
    }
}
