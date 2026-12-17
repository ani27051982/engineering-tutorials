package behavioral.visitor;

/**
 * Creates items by kind name, for configuration and for the shared fixture.
 *
 * @author Animesh Kumar Dubey
 */
public final class CartItems {

    private CartItems() {
    }

    /**
     * Creates an item.
     *
     * @param kind {@code book}, {@code electronics} or {@code food}
     * @param name display name, not empty
     * @param priceCents price in cents, at least 0
     * @param weightGrams weight in grams, at least 0
     * @return the item
     * @throws InvalidItemException for an unknown kind or invalid data
     */
    public static CartItem create(String kind, String name, long priceCents, long weightGrams) {
        return switch (kind) {
            case "book" -> new Book(name, priceCents, weightGrams);
            case "electronics" -> new Electronics(name, priceCents, weightGrams);
            case "food" -> new Food(name, priceCents, weightGrams);
            default -> throw new InvalidItemException("unknown item kind: " + kind);
        };
    }
}
