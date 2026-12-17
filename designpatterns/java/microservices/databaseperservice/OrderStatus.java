package microservices.databaseperservice;

/** Life cycle of an order in the order service. */
public enum OrderStatus {
    /** Credit is reserved. */
    PLACED,
    /** Credit was released. */
    CANCELLED
}
