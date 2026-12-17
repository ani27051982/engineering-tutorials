package structural.decorator;

/**
 * Base beverage: House Blend, {@value #PRICE_CENTS} cents.
 *
 * @author Animesh Kumar Dubey
 */
public final class HouseBlend implements Beverage {

    /** Price of a house blend in cents. */
    public static final int PRICE_CENTS = 150;

    /** Creates a house blend. */
    public HouseBlend() {
        // no state
    }

    @Override
    public int costCents() {
        return PRICE_CENTS;
    }

    @Override
    public String description() {
        return "House Blend";
    }
}
