package behavioral.visitor;

/**
 * An electronics item: full tax, shipping by the started kilogram.
 *
 * @param name display name, not empty
 * @param priceCents price in cents, at least 0
 * @param weightGrams weight in grams, at least 0
 *
 * @author Animesh Kumar Dubey
 */
public record Electronics(String name, long priceCents, long weightGrams) implements CartItem {

    /**
     * Validates the item once, so every visitor can trust the data.
     *
     * @param name display name
     * @param priceCents price in cents
     * @param weightGrams weight in grams
     * @throws InvalidItemException for an empty name or a negative number
     */
    public Electronics {
        CartItem.requireValid(name, priceCents, weightGrams);
    }

    @Override
    public void accept(CartVisitor visitor) {
        visitor.visitElectronics(this);
    }
}
