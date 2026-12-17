package microservices.databaseperservice;

/**
 * Life cycle of an order in the order service.
 *
 * @author Animesh Kumar Dubey
 */
public enum OrderStatus {
    /** Credit is reserved. */
    PLACED,
    /** Credit was released. */
    CANCELLED
}
