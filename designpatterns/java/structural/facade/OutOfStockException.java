package structural.facade;

/**
 * Thrown by {@link Inventory#reserve} when there are not enough units.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutOfStockException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param sku product code
     * @param wanted units requested
     * @param available units in stock
     */
    public OutOfStockException(String sku, int wanted, int available) {
        super("out of stock: " + sku + " wanted " + wanted + ", available " + available);
    }
}
