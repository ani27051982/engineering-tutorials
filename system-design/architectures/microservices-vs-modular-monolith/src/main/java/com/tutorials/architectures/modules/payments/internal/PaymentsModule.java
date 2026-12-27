package com.tutorials.architectures.modules.payments.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentProvider;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.modules.payments.ProviderCharge;
import java.util.List;
import java.util.Optional;

/**
 * Payments implementation: table {@code payments.payments}, one row per payment id.
 *
 * <p>The provider call is never made inside a database transaction (a slow provider would
 * hold row locks and connections for seconds). Instead the row goes to {@code PENDING} in one
 * small transaction, the provider is called, and the answer is stored in a second one. A
 * {@code PENDING} row means "outcome unknown": a retry calls the provider again with the same
 * idempotency key, and the compensation asks the provider to refund or void it.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentsModule implements PaymentsApi {

    private static final String PAYMENTS = "payments";

    private final Schema schema;
    private final PaymentProvider provider;

    /**
     * Creates the module.
     *
     * @param schema   its schema
     * @param provider the payment provider
     */
    public PaymentsModule(Schema schema, PaymentProvider provider) {
        this.schema = schema;
        this.provider = provider;
    }

    @Override
    public PaymentResult charge(String paymentId, String userId, long amountCents) {
        checkId(paymentId);
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        Payment pending = schema.inTransaction(5, () -> {
            Payment p = schema.get(PAYMENTS, paymentId, Payment.class);
            if (p != null && p.providerCalls() > 0 && (p.amountCents() != amountCents
                    || !p.userId().equals(userId))) {
                // The provider answers a known key with the FIRST charge, so the caller would sell
                // this cart for the amount of another one.
                throw new IllegalStateException("payment " + paymentId + " was started for another cart");
            }
            if (p != null && p.status() != PaymentStatus.PENDING) {
                return p;
            }
            int calls = p == null ? 1 : p.providerCalls() + 1;
            Payment next = new Payment(paymentId, userId, amountCents, PaymentStatus.PENDING, calls, null);
            schema.put(PAYMENTS, paymentId, next);
            return next;
        });
        if (pending.status() != PaymentStatus.PENDING) {
            return new PaymentResult(paymentId, pending.status(), true);
        }
        ProviderCharge answer = provider.charge(paymentId, userId, amountCents);
        PaymentStatus status = answer.approved() ? PaymentStatus.APPROVED : PaymentStatus.DECLINED;
        Payment done = schema.inTransaction(5, () -> {
            Payment p = schema.get(PAYMENTS, paymentId, Payment.class);
            if (p.status() != PaymentStatus.PENDING) {
                return p; // a concurrent compensation got there first
            }
            Payment r = new Payment(paymentId, userId, amountCents, status, p.providerCalls(), answer.reference());
            schema.put(PAYMENTS, paymentId, r);
            return r;
        });
        return new PaymentResult(paymentId, done.status(), false);
    }

    @Override
    public PaymentStatus refundIfCharged(String paymentId) {
        checkId(paymentId);
        Payment p = schema.inTransaction(5, () -> {
            Payment known = schema.get(PAYMENTS, paymentId, Payment.class);
            if (known == null) {
                // Nothing known: leave a tombstone. A charge writes its row before it calls the
                // provider, so a late one finds the tombstone and never gets there.
                known = new Payment(paymentId, "?", 1, PaymentStatus.VOIDED, 0, null);
                schema.put(PAYMENTS, paymentId, known);
            }
            return known;
        });
        return switch (p.status()) {
            case DECLINED, REFUNDED, VOIDED -> p.status();
            case APPROVED, PENDING -> {
                boolean moneyBack = provider.refund(paymentId);
                PaymentStatus s = moneyBack || p.status() == PaymentStatus.APPROVED
                        ? PaymentStatus.REFUNDED : PaymentStatus.VOIDED;
                schema.put(PAYMENTS, paymentId, p.with(s));
                yield s;
            }
        };
    }

    @Override
    public Optional<Payment> payment(String paymentId) {
        return Optional.ofNullable(schema.get(PAYMENTS, paymentId, Payment.class));
    }

    @Override
    public List<Payment> unsettled() {
        return schema.scan(PAYMENTS, Payment.class).stream()
                .filter(p -> p.status() == PaymentStatus.APPROVED || p.status() == PaymentStatus.PENDING).toList();
    }

    private static void checkId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("bad payment id " + id);
        }
    }
}
