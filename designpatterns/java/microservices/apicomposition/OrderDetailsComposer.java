package microservices.apicomposition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The order-details endpoint: {@code user} (required) + {@code order} (required) +
 * {@code recommendations} (optional), composed with an {@link ApiComposer}.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderDetailsComposer {

    private final UserService users;
    private final OrderService orders;
    private final RecommendationService recommendations;

    /**
     * Wires the three downstream services.
     *
     * @param users user service
     * @param orders order service
     * @param recommendations recommendation service
     */
    public OrderDetailsComposer(UserService users, OrderService orders, RecommendationService recommendations) {
        this.users = users;
        this.orders = orders;
        this.recommendations = recommendations;
    }

    /**
     * Composes the details of an order. The three calls are independent (each needs only the
     * request's ids), which is what makes a parallel fan-out possible.
     *
     * @param userId the signed-in user
     * @param orderId the order to show
     * @return the composed details, possibly partial
     * @throws CompositionException if the user or the order cannot be fetched, or the order belongs
     *     to another user
     */
    @SuppressWarnings("unchecked")
    public OrderDetails getOrderDetails(String userId, String orderId) {
        Composition c = new ApiComposer()
                .addPart("user", true, () -> users.getUser(userId))
                .addPart("order", true, () -> ownOrder(userId, orderId))
                .addPart("recommendations", false, () -> recommendations.recommend(userId))
                .compose();
        User user = c.value("user", User.class);
        Order order = c.value("order", Order.class);
        long total = 0;
        int count = 0;
        for (OrderLine line : order.items()) {
            total += line.quantity() * line.unitPriceCents();
            count += line.quantity();
        }
        List<String> errors = new ArrayList<>();
        c.errors().forEach(f -> errors.add(f.part()));
        // The recommendation part was registered with a List<String> supplier.
        List<String> recs = (List<String>) c.value("recommendations", List.class);
        return new OrderDetails(orderId, user.name(), order.items(), total, count, recs, errors);
    }

    private Order ownOrder(String userId, String orderId) {
        Order order = orders.getOrder(orderId);
        // Order ids can be guessed, so being signed in is not enough. The answer is the same as
        // for an unknown order: it must not confirm that the id exists.
        if (!order.userId().equals(userId)) {
            throw new IllegalArgumentException("no order " + orderId);
        }
        return order;
    }

    /**
     * Runnable demo of the API Composition lesson: one call fetches the user, the order and the
     * recommendations from three services and merges them into one response. When the optional
     * recommendations fail, the response is partial and names the failed part; when a required
     * part fails, the whole call fails.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.apicomposition.OrderDetailsComposer}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== API Composition: OrderDetailsComposer ==");
        Map<String, User> users = Map.of("u-1", new User("u-1", "Ada"));
        UserService userService = userId -> {
            User u = users.get(userId);
            if (u == null) {
                throw new IllegalArgumentException("no user " + userId);
            }
            return u;
        };
        OrderService orderService = orderId -> new Order(orderId, "u-1",
                List.of(new OrderLine("book", 2, 1500), new OrderLine("pen", 3, 200)));
        OrderDetailsComposer healthy = new OrderDetailsComposer(userService, orderService,
                userId -> List.of("bookmark", "notebook"));
        OrderDetails full = healthy.getOrderDetails("u-1", "o-1");
        System.out.println("all services up -> user=" + full.userName() + ", total=" + full.totalCents()
                + ", items=" + full.itemCount() + ", recommendations=" + full.recommendations()
                + ", errors=" + full.errors());
        // Recommendations are optional: their failure degrades the response instead of failing it.
        OrderDetailsComposer degraded = new OrderDetailsComposer(userService, orderService, userId -> {
            throw new IllegalStateException("recommendations down");
        });
        OrderDetails partial = degraded.getOrderDetails("u-1", "o-1");
        System.out.println("recommendations down -> total=" + partial.totalCents() + ", recommendations="
                + partial.recommendations() + ", errors=" + partial.errors());
        try {
            degraded.getOrderDetails("u-404", "o-1");
        } catch (CompositionException e) {
            System.out.println("unknown user (required part) -> error: " + e.getMessage() + " [part=" + e.part() + "]");
        }
        // The generic composer underneath, used directly.
        Composition c = new ApiComposer()
                .addPart("price", true, () -> 1999L)
                .addPart("stock", false, () -> {
                    throw new IllegalStateException("inventory timeout");
                })
                .compose();
        System.out.println("ApiComposer price+stock -> values=" + c.values() + ", errors=" + c.errors());
    }
}
