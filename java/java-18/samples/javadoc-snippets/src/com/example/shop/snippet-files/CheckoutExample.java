import com.example.shop.PriceCalculator;

/**
 * External snippet file for PriceCalculator's Javadoc; also a runnable program.
 *
 * <p>Only the lines between "@start region" and "@end" appear in the generated docs.
 *
 * @author Animesh Kumar Dubey
 */
public class CheckoutExample {

    /** Prints the total of a sample order; the integration test runs it. */
    public static void main(String[] args) {
        int quantityHiddenFromDocs = 3;
        // @start region="checkout"
        PriceCalculator calculator = new PriceCalculator(25); // @link substring="PriceCalculator" target="PriceCalculator"
        long total = calculator.totalCents(quantityHiddenFromDocs, 400); // @replace substring="quantityHiddenFromDocs" replacement="3"
        System.out.println("total = " + total);
        // @end
    }
}
