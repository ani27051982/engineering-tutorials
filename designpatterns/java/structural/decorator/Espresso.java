package structural.decorator;

/**
 * Base beverage: Espresso, {@value #PRICE_CENTS} cents.
 *
 * @author Animesh Kumar Dubey
 */
public final class Espresso implements Beverage {

    /** Price of an espresso in cents. */
    public static final int PRICE_CENTS = 200;

    /** Creates an espresso. */
    public Espresso() {
        // no state
    }

    @Override
    public int costCents() {
        return PRICE_CENTS;
    }

    @Override
    public String description() {
        return "Espresso";
    }
}
