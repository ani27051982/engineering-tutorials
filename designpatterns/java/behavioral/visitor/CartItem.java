package behavioral.visitor;

/**
 * An element of the Visitor pattern. {@link #accept(CartVisitor)} calls the visitor method for the
 * item's own kind: that call is the double dispatch (the item picks the method, the visitor object
 * picks the code). The interface is sealed, so the compiler knows the complete list of kinds that
 * every visitor must handle.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface CartItem permits Book, Electronics, Food {

    /**
     * Display name.
     *
     * @return the name, never empty
     */
    String name();

    /**
     * Price of one item.
     *
     * @return price in cents, at least 0
     */
    long priceCents();

    /**
     * Shipping weight.
     *
     * @return weight in grams, at least 0
     */
    long weightGrams();

    /**
     * Calls the {@code visit} method of {@code visitor} for this item's kind.
     *
     * @param visitor the operation to run on this item
     */
    void accept(CartVisitor visitor);

    /**
     * Shared validation for the item records.
     *
     * @param name item name
     * @param priceCents price in cents
     * @param weightGrams weight in grams
     * @throws InvalidItemException for an empty name or a negative number
     */
    static void requireValid(String name, long priceCents, long weightGrams) {
        if (name == null || name.isEmpty()) {
            throw new InvalidItemException("name must not be empty");
        }
        if (priceCents < 0 || weightGrams < 0) {
            throw new InvalidItemException(name + ": price and weight must not be negative");
        }
    }
}
