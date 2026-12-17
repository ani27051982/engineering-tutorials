package microservices.apicomposition;

import java.util.ArrayList;
import java.util.List;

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
     * @throws CompositionException if the user or the order cannot be fetched
     */
    @SuppressWarnings("unchecked")
    public OrderDetails getOrderDetails(String userId, String orderId) {
        Composition c = new ApiComposer()
                .addPart("user", true, () -> users.getUser(userId))
                .addPart("order", true, () -> orders.getOrder(orderId))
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
}
