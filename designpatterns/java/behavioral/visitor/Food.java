package behavioral.visitor;

/**
 * A food item: reduced tax, shipping by the started 100 g with a minimum.
 *
 * @param name display name, not empty
 * @param priceCents price in cents, at least 0
 * @param weightGrams weight in grams, at least 0
 *
 * @author Animesh Kumar Dubey
 */
public record Food(String name, long priceCents, long weightGrams) implements CartItem {

    /**
     * Validates the item once, so every visitor can trust the data.
     *
     * @param name display name
     * @param priceCents price in cents
     * @param weightGrams weight in grams
     * @throws InvalidItemException for an empty name or a negative number
     */
    public Food {
        CartItem.requireValid(name, priceCents, weightGrams);
    }

    @Override
    public void accept(CartVisitor visitor) {
        visitor.visitFood(this);
    }
}
