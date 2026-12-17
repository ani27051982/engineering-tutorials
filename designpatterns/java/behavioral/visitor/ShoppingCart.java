package behavioral.visitor;

import java.util.ArrayList;
import java.util.List;

/**
 * The object structure: holds the items and walks a visitor over them in
 * insertion order.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShoppingCart {

    private final List<CartItem> items = new ArrayList<>();

    /** Creates an empty cart. */
    public ShoppingCart() {
        // empty
    }

    /**
     * Appends an item.
     *
     * @param item the item, not null
     * @return this cart, for chaining
     */
    public ShoppingCart add(CartItem item) {
        if (item == null) {
            throw new IllegalArgumentException("item must not be null");
        }
        items.add(item);
        return this;
    }

    /**
     * The items in insertion order.
     *
     * @return an unmodifiable copy
     */
    public List<CartItem> items() {
        return List.copyOf(items);
    }

    /**
     * Lets {@code visitor} see every item, in insertion order.
     *
     * @param visitor the operation to run
     */
    public void accept(CartVisitor visitor) {
        for (CartItem item : items) {
            item.accept(visitor);
        }
    }
}
