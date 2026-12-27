package com.tutorials.architectures.modules.orders;

import java.util.List;

/**
 * The result of a checkout, with the steps it took and the compensations it ran (the
 * worked examples print both).
 *
 * @param orderId       the order id
 * @param outcome       what happened
 * @param amountCents   order total
 * @param steps         the forward steps, in order
 * @param compensations the undo steps, in order (empty when nothing had to be undone)
 * @param error         the failure message, or null
 * @author Animesh Kumar Dubey
 */
public record CheckoutResult(String orderId, CheckoutOutcome outcome, long amountCents, List<String> steps,
                             List<String> compensations, String error) {

    /** Copies the lists. */
    public CheckoutResult {
        steps = List.copyOf(steps);
        compensations = List.copyOf(compensations);
    }

    /** @return true if the order is confirmed or on its way there */
    public boolean ok() {
        return outcome == CheckoutOutcome.CONFIRMED || outcome == CheckoutOutcome.PENDING;
    }
}
