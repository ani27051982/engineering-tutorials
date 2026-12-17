package structural.facade;

import java.util.HashMap;
import java.util.Map;

/**
 * Subsystem 1 of the facade lesson: stock levels per SKU.
 *
 * @author Animesh Kumar Dubey
 */
public final class Inventory {

    private final Map<String, Integer> stock = new HashMap<>();

    /** Creates an empty inventory. */
    public Inventory() {
        // no stock yet
    }

    /**
     * Adds units of a SKU.
     *
     * @param sku product code
     * @param quantity units to add, positive
     * @throws IllegalArgumentException if the quantity is not positive
     */
    public void addStock(String sku, int quantity) {
        requirePositive(quantity);
        stock.merge(sku, quantity, Integer::sum);
    }

    /**
     * Units currently available.
     *
     * @param sku product code
     * @return available units, 0 for an unknown SKU
     */
    public int available(String sku) {
        return stock.getOrDefault(sku, 0);
    }

    /**
     * Takes units out of stock for an order. All or nothing: on failure nothing changes.
     *
     * @param sku product code
     * @param quantity units to reserve, positive
     * @throws IllegalArgumentException if the quantity is not positive
     * @throws OutOfStockException if fewer units are available
     */
    public void reserve(String sku, int quantity) {
        requirePositive(quantity);
        int have = available(sku);
        if (have < quantity) {
            throw new OutOfStockException(sku, quantity, have);
        }
        stock.put(sku, have - quantity);
    }

    /**
     * Puts previously reserved units back (compensation for {@link #reserve}).
     *
     * @param sku product code
     * @param quantity units to return, positive
     */
    public void release(String sku, int quantity) {
        addStock(sku, quantity);
    }

    private static void requirePositive(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
    }
}
