package behavioral.chainofresponsibility;

import java.util.ArrayList;
import java.util.List;

/**
 * The handler of the Chain of Responsibility pattern: approves an expense claim or passes it on.
 *
 * <p>Each approver knows only its own successor. {@link #approve(long)} validates the amount once
 * and then walks the chain: every handler adds its name to the path, approves when
 * {@link #canApprove(long)} is true, and otherwise forwards to its successor. When the last handler
 * cannot approve, the result is {@link ApprovalResult#REJECTED} with every handler in the path.
 *
 * <p>Behaviour matches {@code chainofresponsibility.json}.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class Approver {

    private final String name;
    private final long limitCents;
    private Approver next;

    /**
     * Creates a handler without a successor.
     *
     * @param name shown in results
     * @param limitCents highest amount this handler may approve (inclusive)
     */
    protected Approver(String name, long limitCents) {
        this.name = name;
        this.limitCents = limitCents;
    }

    /**
     * Builds TeamLead -&gt; Manager -&gt; Director.
     *
     * @return the head of the chain
     */
    public static Approver defaultChain() {
        Approver head = new TeamLead();
        head.setNext(new Manager()).setNext(new Director());
        return head;
    }

    /**
     * Name used in {@link ApprovalResult}.
     *
     * @return the handler name
     */
    public final String name() {
        return name;
    }

    /**
     * Highest amount this handler approves.
     *
     * @return the limit in cents
     */
    public final long limitCents() {
        return limitCents;
    }

    /**
     * Links a successor and returns it, so {@code lead.setNext(m).setNext(d)} builds lead -&gt; m -&gt; d.
     *
     * @param handler the successor
     * @return {@code handler}
     */
    public final Approver setNext(Approver handler) {
        this.next = handler;
        return handler;
    }

    /**
     * The successor.
     *
     * @return the next handler, or {@code null} at the end of the chain
     */
    public final Approver nextHandler() {
        return next;
    }

    /**
     * Whether this handler approves the amount itself. Override to change one handler's rule
     * without touching the others.
     *
     * @param amountCents the claim
     * @return {@code amountCents <= limitCents()}
     */
    public boolean canApprove(long amountCents) {
        return amountCents <= limitCents;
    }

    /**
     * Starts the walk at this handler.
     *
     * @param amountCents the claim, not negative
     * @return who approved (or {@link ApprovalResult#REJECTED}) and the path walked
     * @throws IllegalArgumentException if {@code amountCents} is negative (checked once, here)
     */
    public final ApprovalResult approve(long amountCents) {
        if (amountCents < 0) {
            throw new IllegalArgumentException("amount must not be negative: " + amountCents);
        }
        return handle(amountCents, new ArrayList<>());
    }

    // Private on purpose: callers cannot enter the walk without the validation in approve().
    private ApprovalResult handle(long amountCents, List<String> path) {
        path.add(name); // record before deciding, so a rejection still shows who looked
        if (canApprove(amountCents)) {
            return new ApprovalResult(name, path);
        }
        if (next == null) {
            return new ApprovalResult(ApprovalResult.REJECTED, path);
        }
        return next.handle(amountCents, path);
    }
}
