package com.tutorials.architectures.sim;

import com.tutorials.architectures.modules.payments.PaymentProvider;
import com.tutorials.architectures.modules.payments.ProviderCharge;
import com.tutorials.architectures.shared.DependencyException;

/**
 * The payment provider inside the simulation. Its latency is simulated by the flows; by the
 * time the payments module calls it, the flow has already decided (from simulated time)
 * whether the answer arrived before the client timeout. A user id starting with
 * {@code declined} is declined.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimPaymentProvider implements PaymentProvider {

    private boolean timedOut;
    private long charges;
    private long refunds;

    /** @param timedOut true: the next calls throw a timeout (the flow waited the full client timeout) */
    void setTimedOut(boolean timedOut) {
        this.timedOut = timedOut;
    }

    @Override
    public ProviderCharge charge(String key, String userId, long amountCents) {
        if (timedOut) {
            throw new DependencyException("psp", DependencyException.Kind.TIMEOUT, "no answer within the client timeout");
        }
        charges++;
        boolean ok = !userId.startsWith("declined");
        return new ProviderCharge(ok, ok ? "sim-" + key : null, ok ? null : "card declined");
    }

    @Override
    public boolean refund(String key) {
        refunds++;
        return false;
    }

    /** @return charges answered */
    public long charges() {
        return charges;
    }

    /** @return refund or void calls */
    public long refunds() {
        return refunds;
    }
}
