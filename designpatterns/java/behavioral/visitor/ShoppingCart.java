package behavioral.visitor;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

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

    /**
     * Runnable demo of the Visitor lesson: three operations (tax, shipping, weight) run over the
     * same cart without adding a method to the item classes; double dispatch picks the right
     * {@code visit} per item kind. Shows an empty cart and an invalid item.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.visitor.ShoppingCart}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Visitor: ShoppingCart ==");
        ShoppingCart cart = new ShoppingCart()
                .add(new Book("Dune", 1999, 400))
                .add(new Electronics("Headphones", 5000, 250))
                .add(CartItems.create("food", "Coffee", 1250, 1000));
        System.out.println("cart -> " + cart.items());
        System.out.println("TAX_PERCENT -> " + new TreeMap<>(TaxVisitor.TAX_PERCENT));
        // item.accept(visitor) calls back visitBook/visitElectronics/visitFood: that is the double dispatch.
        TaxVisitor tax = new TaxVisitor();
        cart.accept(tax);
        System.out.println("TaxVisitor -> per item " + tax.perItemCents() + ", total " + tax.totalCents() + " cents");
        ShippingVisitor shipping = new ShippingVisitor();
        cart.accept(shipping);
        System.out.println("ShippingVisitor -> per item " + shipping.perItemCents() + ", total "
                + shipping.totalCents() + " cents");
        WeightVisitor weight = new WeightVisitor();
        cart.accept(weight);
        System.out.println("WeightVisitor -> total " + weight.totalGrams() + " g");
        TaxVisitor emptyTax = new TaxVisitor();
        new ShoppingCart().accept(emptyTax);
        System.out.println("empty cart TaxVisitor -> total " + emptyTax.totalCents());
        try {
            new Food("Bread", -1, 500);
        } catch (InvalidItemException e) {
            System.out.println("new Food(\"Bread\", -1, 500) -> error: " + e.getMessage());
        }
    }
}
