package microservices.apicomposition;

import java.util.List;

/**
 * An order, owned by the order service.
 *
 * @param id order id
 * @param userId owner
 * @param items order lines (copied, unmodifiable)
 *
 * @author Animesh Kumar Dubey
 */
public record Order(String id, String userId, List<OrderLine> items) {

    /**
     * Copies the lines.
     *
     * @param id order id
     * @param userId owner
     * @param items order lines
     */
    public Order {
        items = List.copyOf(items);
    }
}
