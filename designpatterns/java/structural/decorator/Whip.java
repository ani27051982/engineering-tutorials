package structural.decorator;

/**
 * Add-on: Whip, {@value #PRICE_CENTS} cents.
 *
 * @author Animesh Kumar Dubey
 */
public final class Whip extends AddonDecorator {

    /** Price of the add-on in cents. */
    public static final int PRICE_CENTS = 70;

    /**
     * Adds whip to a beverage.
     *
     * @param inner the beverage to decorate
     */
    public Whip(Beverage inner) {
        super(inner, "Whip", PRICE_CENTS);
    }
}
