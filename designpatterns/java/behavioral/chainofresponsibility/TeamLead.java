package behavioral.chainofresponsibility;

/** Approves claims up to 1,000.00 (100000 cents). */
public class TeamLead extends Approver {

    /** Creates a TeamLead without a successor. */
    public TeamLead() {
        super("TeamLead", 100_000L);
    }
}
