package behavioral.chainofresponsibility;

/**
 * Approves claims up to 20,000.00 (2000000 cents).
 *
 * @author Animesh Kumar Dubey
 */
public class Director extends Approver {

    /** Creates a Director without a successor. */
    public Director() {
        super("Director", 2_000_000L);
    }
}
