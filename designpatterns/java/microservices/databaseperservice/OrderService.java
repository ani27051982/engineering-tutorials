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

    /**
     * Runnable demo of the Database per Service lesson: the order service keeps its own orders and
     * never reads the customer table; it reserves and releases credit through the customer
     * service's API, which owns the credit rule. Then the shared-database anti-pattern: a second
     * writer with a copied, outdated rule over-commits a customer.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.databaseperservice.OrderService}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Database per Service: OrderService + CustomerService ==");
        CustomerService customers = new CustomerService();
        customers.registerCustomer("c1", 10_000);
        OrderService orders = new OrderService(customers);
        System.out.println("registerCustomer(c1, limit 10000) -> available " + customers.availableCredit("c1"));
        Order o1 = orders.placeOrder("o1", "c1", 6_000);
        System.out.println("placeOrder(o1, 6000) -> " + o1 + ", available " + customers.availableCredit("c1"));
        try {
            orders.placeOrder("o2", "c1", 6_000);
        } catch (CreditLimitExceededException e) {
            System.out.println("placeOrder(o2, 6000) -> error: " + e.getMessage() + "; o2 stored: "
                    + orders.getOrder("o2").isPresent());
        }
        orders.cancelOrder("o1");
        System.out.println("cancelOrder(o1) -> status " + orders.orderStatus("o1") + ", available "
                + customers.availableCredit("c1"));
        try {
            orders.placeOrder("o3", "c9", 100);
        } catch (UnknownCustomerException e) {
            System.out.println("placeOrder(o3, unknown customer c9) -> error: " + e.getMessage());
        }

        // Anti-pattern for contrast: two services writing the same customer row.
        SharedDatabase db = new SharedDatabase();
        db.customers().put("c1", new SharedDatabase.CustomerRow(10_000));
        SharedDatabaseOrderService shared = new SharedDatabaseOrderService(db);
        shared.placeOrder("o1", "c1", 6_000);
        shared.placeOrder("o2", "c1", 6_000);
        System.out.println("shared database, two orders of 6000 against limit 10000 -> overCommitted(c1) = "
                + db.overCommitted("c1") + " (each order checked only its own amount)");
    }
}
