package microservices.apicomposition;

/**
 * Downstream: orders. A thrown {@link RuntimeException} means the call failed.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface OrderService {

    /**
     * Calls the service.
     *
     * @param orderId order id
     * @return the order
     */
    Order getOrder(String orderId);
}
