package com.tutorials.architectures.monolith;

import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import java.util.Optional;

/**
 * The strangler fig seam for extracting payments from the monolith. The orders module keeps
 * calling {@link PaymentsApi}; this router sends a growing share of NEW payments to the
 * extracted payments service and keeps every existing payment where it lives (a refund of an
 * old payment must find it). At 100% the monolith's payments module only serves old rows,
 * and once those are backfilled or aged out it can be deleted.
 *
 * <p>Payments is the right first candidate in this shop: the monolith already calls it
 * OUTSIDE the checkout transaction (the provider is remote anyway), so moving it out of the
 * process does not break any ACID guarantee.
 *
 * @author Animesh Kumar Dubey
 */
public final class StranglerPayments implements PaymentsApi {

    private PaymentsApi legacy;
    private final PaymentsApi extracted;
    private volatile int percent;
    private long toLegacy;
    private long toExtracted;

    /**
     * Creates the router.
     *
     * @param extracted the extracted payments service (its client)
     */
    public StranglerPayments(PaymentsApi extracted) {
        this.extracted = extracted;
    }

    /**
     * Wires the monolith's own payments module (called from {@code MonolithApp}'s constructor).
     *
     * @param legacy the in-process module
     * @return this router
     */
    public StranglerPayments wrap(PaymentsApi legacy) {
        this.legacy = legacy;
        return this;
    }

    /** @param percent share of new payments sent to the extracted service, 0 to 100 */
    public void setPercent(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be 0 to 100");
        }
        this.percent = percent;
    }

    /** @return payments charged through the monolith's module */
    public synchronized long toLegacy() {
        return toLegacy;
    }

    /** @return payments charged through the extracted service */
    public synchronized long toExtracted() {
        return toExtracted;
    }

    private PaymentsApi home(String paymentId) {
        if (extracted.payment(paymentId).isPresent()) {
            return extracted;
        }
        if (legacy.payment(paymentId).isPresent()) {
            return legacy;
        }
        // a new payment: a stable hash of its id decides, so a retry goes to the same side
        return Math.floorMod(paymentId.hashCode(), 100) < percent ? extracted : legacy;
    }

    @Override
    public PaymentResult charge(String paymentId, String userId, long amountCents) {
        PaymentsApi target = home(paymentId);
        synchronized (this) {
            if (target == extracted) {
                toExtracted++;
            } else {
                toLegacy++;
            }
        }
        return target.charge(paymentId, userId, amountCents);
    }

    @Override
    public PaymentStatus refundIfCharged(String paymentId) {
        return home(paymentId).refundIfCharged(paymentId);
    }

    @Override
    public Optional<Payment> payment(String paymentId) {
        Optional<Payment> p = extracted.payment(paymentId);
        return p.isPresent() ? p : legacy.payment(paymentId);
    }
}
