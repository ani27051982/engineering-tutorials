package behavioral.chainofresponsibility;

import java.util.List;

/**
 * Outcome of one claim.
 *
 * @param approvedBy name of the approving handler, or {@link #REJECTED}
 * @param path every handler that looked at the claim, in order
 *
 * @author Animesh Kumar Dubey
 */
public record ApprovalResult(String approvedBy, List<String> path) {

    /** {@link #approvedBy()} when nobody in the chain could approve. */
    public static final String REJECTED = "rejected";

    /**
     * Copies the path so the result is immutable.
     *
     * @param approvedBy name of the approving handler, or {@link #REJECTED}
     * @param path handlers walked, in order
     */
    public ApprovalResult {
        path = List.copyOf(path);
    }

    /**
     * Whether some handler approved the claim.
     *
     * @return false for {@link #REJECTED}
     */
    public boolean approved() {
        return !REJECTED.equals(approvedBy);
    }
}
