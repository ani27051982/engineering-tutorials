package behavioral.chainofresponsibility;

/**
 * Approves claims up to 5,000.00 (500000 cents).
 *
 * @author Animesh Kumar Dubey
 */
public class Manager extends Approver {

    /** Creates a Manager without a successor. */
    public Manager() {
        super("Manager", 500_000L);
    }
}
