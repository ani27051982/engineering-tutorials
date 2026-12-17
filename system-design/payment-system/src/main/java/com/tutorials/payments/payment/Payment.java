package com.tutorials.payments.payment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One payment and its history (example 3). State changes go through {@link #moveTo},
 * which applies {@link PaymentStateMachine}; callers that must check and act atomically
 * (apply a provider answer, refund) synchronize on the payment.
 *
 * @author Animesh Kumar Dubey
 */
public final class Payment {

    /**
     * One entry of the history.
     *
     * @param status the state entered
     * @param at     when
     * @param note   why
     */
    public record Transition(PaymentStatus status, Instant at, String note) {
    }

    private final String id;
    private final PaymentRequest request;
    private final List<Transition> history = new ArrayList<>();
    private final List<ChargeAttempt> attempts = new ArrayList<>();
    private PaymentStatus status = PaymentStatus.CREATED;
    private String providerChargeId;
    private String failureReason;
    private long refundedMinor;

    /**
     * @param id      payment id (also the provider idempotency key)
     * @param request what was asked
     * @param at      creation time
     */
    public Payment(String id, PaymentRequest request, Instant at) {
        this.id = id;
        this.request = request;
        history.add(new Transition(PaymentStatus.CREATED, at, request.merchantId()));
    }

    /**
     * @param next the state to enter
     * @param at   when
     * @param note why
     * @throws IllegalPaymentTransitionException if the table does not allow it
     */
    public synchronized void moveTo(PaymentStatus next, Instant at, String note) {
        if (!PaymentStateMachine.canMove(status, next)) {
            throw new IllegalPaymentTransitionException(id, status, next);
        }
        status = next;
        history.add(new Transition(next, at, note));
    }

    /**
     * Records one provider call (used by the service only).
     *
     * @param attempt the call
     */
    public synchronized void recordAttempt(ChargeAttempt attempt) {
        attempts.add(attempt);
    }

    /**
     * Notes the wait chosen after the last call.
     *
     * @param millis back-off in milliseconds
     */
    public synchronized void setBackoffOfLastAttempt(long millis) {
        ChargeAttempt last = attempts.removeLast();
        attempts.add(new ChargeAttempt(last.number(), last.at(), last.outcome(), millis));
    }

    /**
     * @param chargeId the provider charge id, once known
     */
    public synchronized void setProviderChargeId(String chargeId) {
        this.providerChargeId = chargeId;
    }

    /**
     * @param reason why it failed or is unknown, or null to clear
     */
    public synchronized void setFailureReason(String reason) {
        this.failureReason = reason;
    }

    /**
     * @param amount amount just refunded
     */
    public synchronized void addRefunded(long amount) {
        refundedMinor += amount;
    }

    /** @return payment id */
    public String id() {
        return id;
    }

    /** @return the original request */
    public PaymentRequest request() {
        return request;
    }

    /** @return current state */
    public synchronized PaymentStatus status() {
        return status;
    }

    /** @return the provider charge id, or null */
    public synchronized String providerChargeId() {
        return providerChargeId;
    }

    /** @return refunded so far */
    public synchronized long refundedMinor() {
        return refundedMinor;
    }

    /** @return every state entered, oldest first */
    public synchronized List<Transition> history() {
        return List.copyOf(history);
    }

    /** @return provider calls, oldest first */
    public synchronized List<ChargeAttempt> attempts() {
        return List.copyOf(attempts);
    }

    /** @return an immutable snapshot */
    public synchronized PaymentView view() {
        return new PaymentView(id, request.merchantId(), request.amountMinor(), request.currency(), status,
                providerChargeId, failureReason, refundedMinor, List.copyOf(attempts));
    }
}
