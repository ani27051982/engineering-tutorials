package microservices.apicomposition;

import java.util.List;

/**
 * The composed response of the order-details endpoint.
 *
 * @param orderId order id
 * @param userName the customer's name (from the user service)
 * @param items order lines (from the order service)
 * @param totalCents sum of quantity times unit price
 * @param itemCount sum of quantities
 * @param recommendations skus, an empty list when there is nothing to recommend, or null when
 *     that optional part failed
 * @param errors names of the optional parts that failed
 *
 * @author Animesh Kumar Dubey
 */
public record OrderDetails(String orderId, String userName, List<OrderLine> items, long totalCents,
                           int itemCount, List<String> recommendations, List<String> errors) {

    /**
     * Copies the lists (recommendations may be null).
     *
     * @param orderId order id
     * @param userName customer name
     * @param items order lines
     * @param totalCents total in cents
     * @param itemCount number of items
     * @param recommendations skus or null
     * @param errors failed optional parts
     */
    public OrderDetails {
        items = List.copyOf(items);
        recommendations = recommendations == null ? null : List.copyOf(recommendations);
        errors = List.copyOf(errors);
    }
}
