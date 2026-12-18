package com.tutorials.architectures.modules.orders;

import com.tutorials.architectures.modules.cart.CartLine;
import java.util.ArrayList;
import java.util.List;

/**
 * One saga in flight: what it is buying, where it is, and what it has done so far. Every
 * step method of {@link SagaOrders} takes a run and returns the next one.
 *
 * @param orderId       the order id
 * @param userId        the customer
 * @param lines         what is bought
 * @param amountCents   total
 * @param step          where it is
 * @param failure       the outcome to report once compensated, or null while going forward
 * @param reason        why it failed, or null
 * @param steps         forward steps so far
 * @param compensations undo steps so far
 * @author Animesh Kumar Dubey
 */
public record SagaRun(String orderId, String userId, List<CartLine> lines, long amountCents, SagaStep step,
                      CheckoutOutcome failure, String reason, List<String> steps, List<String> compensations) {

    /** Copies the lists. */
    public SagaRun {
        lines = List.copyOf(lines);
        steps = List.copyOf(steps);
        compensations = List.copyOf(compensations);
    }

    /**
     * Next state with one more forward step.
     *
     * @param next the step
     * @param note what happened
     * @return the new run
     */
    public SagaRun forward(SagaStep next, String note) {
        List<String> s = new ArrayList<>(steps);
        if (note != null) {
            s.add(note);
        }
        return new SagaRun(orderId, userId, lines, amountCents, next, failure, reason, s, compensations);
    }

    /**
     * Marks the run as failed; the caller then compensates.
     *
     * @param outcome what to report
     * @param why     the reason
     * @param note    the step note
     * @return the new run
     */
    public SagaRun fail(CheckoutOutcome outcome, String why, String note) {
        List<String> s = new ArrayList<>(steps);
        s.add(note);
        return new SagaRun(orderId, userId, lines, amountCents, step, outcome, why, s, compensations);
    }

    /**
     * Next state with one more compensation.
     *
     * @param next the step
     * @param note what was undone
     * @return the new run
     */
    public SagaRun undo(SagaStep next, String note) {
        List<String> c = new ArrayList<>(compensations);
        if (note != null) {
            c.add(note);
        }
        return new SagaRun(orderId, userId, lines, amountCents, next, failure, reason, steps, c);
    }

    /** @return true if a step failed and the run must be compensated */
    public boolean failed() {
        return failure != null;
    }
}
