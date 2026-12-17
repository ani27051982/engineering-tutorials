package structural.decorator;

/**
 * Add-on: Milk, {@value #PRICE_CENTS} cents.
 *
 * @author Animesh Kumar Dubey
 */
public final class Milk extends AddonDecorator {

    /** Price of the add-on in cents. */
    public static final int PRICE_CENTS = 50;

    /**
     * Adds milk to a beverage.
     *
     * @param inner the beverage to decorate
     */
    public Milk(Beverage inner) {
        super(inner, "Milk", PRICE_CENTS);
    }
}
