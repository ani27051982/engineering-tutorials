package com.tutorials.payments.payment;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The allowed transitions, in one table (example 3).
 *
 * <pre>
 *   CREATED            -> PROCESSING
 *   PROCESSING         -> SUCCEEDED | FAILED | UNKNOWN
 *   UNKNOWN            -> SUCCEEDED | FAILED          (lookup or webhook)
 *   SUCCEEDED          -> PARTIALLY_REFUNDED | REFUNDED
 *   PARTIALLY_REFUNDED -> PARTIALLY_REFUNDED | REFUNDED
 *   FAILED, REFUNDED: final
 * </pre>
 * The capture is posted to the ledger on the one transition into {@code SUCCEEDED}, so a
 * duplicated webhook or a second lookup, which find the payment already succeeded, can
 * never post it twice.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentStateMachine {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = new EnumMap<>(PaymentStatus.class);

    static {
        ALLOWED.put(PaymentStatus.CREATED, EnumSet.of(PaymentStatus.PROCESSING));
        ALLOWED.put(PaymentStatus.PROCESSING,
                EnumSet.of(PaymentStatus.SUCCEEDED, PaymentStatus.FAILED, PaymentStatus.UNKNOWN));
        ALLOWED.put(PaymentStatus.UNKNOWN, EnumSet.of(PaymentStatus.SUCCEEDED, PaymentStatus.FAILED));
        ALLOWED.put(PaymentStatus.SUCCEEDED,
                EnumSet.of(PaymentStatus.PARTIALLY_REFUNDED, PaymentStatus.REFUNDED));
        ALLOWED.put(PaymentStatus.PARTIALLY_REFUNDED,
                EnumSet.of(PaymentStatus.PARTIALLY_REFUNDED, PaymentStatus.REFUNDED));
        ALLOWED.put(PaymentStatus.FAILED, EnumSet.noneOf(PaymentStatus.class));
        ALLOWED.put(PaymentStatus.REFUNDED, EnumSet.noneOf(PaymentStatus.class));
    }

    private PaymentStateMachine() {
    }

    /**
     * @param from current state
     * @param to   requested state
     * @return true if allowed
     */
    public static boolean canMove(PaymentStatus from, PaymentStatus to) {
        return ALLOWED.get(from).contains(to);
    }

    /**
     * @param from a state
     * @return the states it may move to
     */
    public static Set<PaymentStatus> next(PaymentStatus from) {
        Set<PaymentStatus> s = ALLOWED.get(from);
        return s.isEmpty() ? EnumSet.noneOf(PaymentStatus.class) : EnumSet.copyOf(s);
    }
}
