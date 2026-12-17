package microservices.apicomposition;

/** Downstream: orders. A thrown {@link RuntimeException} means the call failed. */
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
