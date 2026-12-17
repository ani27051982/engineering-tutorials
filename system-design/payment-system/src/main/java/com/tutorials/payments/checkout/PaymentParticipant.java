package com.tutorials.payments.checkout;

import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.risk.RiskDecision;
import com.tutorials.payments.risk.RiskGate;
import com.tutorials.payments.risk.RiskRequest;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.Sleeper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The payment step of the checkout saga: risk check, routed charge, ledger capture.
 *
 * <p>Two local transactions around the provider call, never one: a database transaction
 * must not stay open for a 10-second provider timeout.
 * <ol>
 *   <li>tx 1: inbox check, then create the payment as {@code PROCESSING} (the durable
 *       intent: if the process dies during the call, a sweeper finds it);</li>
 *   <li>risk check within its budget, then the router (outside any transaction);</li>
 *   <li>tx 2: post the capture to the merchant's ledger shard, mark the payment and write
 *       {@code PaymentCaptured} to the outbox, together. The payment row lives with the
 *       merchant's shard in production, so this is one database transaction.</li>
 * </ol>
 * The payment id is {@code pay_<orderId>}: one payment per order, whatever is redelivered.
 * A second {@code ChargeRequested} for the same order (a new message id, so the inbox
 * cannot see it) is still refused by the payment row, which matters because the router
 * might send the second attempt to a different provider, where the first provider's
 * deduplication cannot help.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentParticipant {

    /** Status of a payment in the saga. */
    public enum Status {
        /** Recorded, being charged. */
        PROCESSING,
        /** Held by the risk check. */
        IN_REVIEW,
        /** Charged and captured in the ledger. */
        SUCCEEDED,
        /** Not charged (declined, refused, risk). */
        FAILED,
        /** A provider timed out and could not say what happened; pinned to it. */
        UNKNOWN,
        /** Charged, then refunded by compensation. */
        REFUNDED
    }

    /** One payment. */
    public static final class Payment {
        private final String paymentId;
        private final String orderId;
        private final String merchantId;
        private final long amountMinor;
        private final String currency;
        private final String cardToken;
        private Status status = Status.PROCESSING;
        private String psp;
        private String chargeId;
        private String risk;
        private final List<String> trail = new ArrayList<>();

        Payment(String paymentId, Message m) {
            this.paymentId = paymentId;
            this.orderId = m.orderId();
            this.merchantId = m.stringField("merchantId");
            this.amountMinor = m.longField("amountMinor");
            this.currency = m.stringField("currency");
            this.cardToken = m.stringField("cardToken");
        }

        /** @return the payment id */
        public String paymentId() {
            return paymentId;
        }

        /** @return the order */
        public String orderId() {
            return orderId;
        }

        /** @return the merchant */
        public String merchantId() {
            return merchantId;
        }

        /** @return amount */
        public long amountMinor() {
            return amountMinor;
        }

        /** @return status */
        public Status status() {
            return status;
        }

        /** @return the provider that holds the charge (or that an UNKNOWN payment is pinned to) */
        public String psp() {
            return psp;
        }

        /** @return the provider's charge id */
        public String chargeId() {
            return chargeId;
        }

        /** @return the risk gate's decision and reason */
        public String risk() {
            return risk;
        }

        /** @return routing and resolution steps, oldest first */
        public List<String> trail() {
            return List.copyOf(trail);
        }
    }

    private final ServiceDatabase db;
    private final Clock clock;
    private final Sleeper sleeper;
    private final RiskGate risk;
    private final PspRouter router;
    private final ShardedLedger ledger;
    private final FeeSchedule fees;
    private final Map<String, Payment> payments = new LinkedHashMap<>();

    /**
     * @param db      this service's database
     * @param clock   injected clock
     * @param sleeper spends provider latency and waits
     * @param risk    the risk gate
     * @param router  the provider router
     * @param ledger  the sharded ledger
     * @param fees    our fee
     * @param bus     where commands arrive
     */
    public PaymentParticipant(ServiceDatabase db, Clock clock, Sleeper sleeper, RiskGate risk, PspRouter router,
                              ShardedLedger ledger, FeeSchedule fees, MessageBus bus) {
        this.db = db;
        this.clock = clock;
        this.sleeper = sleeper;
        this.risk = risk;
        this.router = router;
        this.ledger = ledger;
        this.fees = fees;
        bus.subscribe("ChargeRequested", this::onChargeRequested);
        bus.subscribe("RefundRequested", this::onRefundRequested);
    }

    /**
     * @param orderId an order
     * @return its payment id
     */
    public static String paymentIdFor(String orderId) {
        return "pay_" + orderId;
    }

    private void onChargeRequested(Message m) {
        String id = paymentIdFor(m.orderId());
        Payment p = db.transaction(tx -> {
            if (!tx.firstDelivery(m) || payments.containsKey(id)) {
                return null; // redelivered message, or a second request for the same order
            }
            Payment created = new Payment(id, m);
            payments.put(id, created);
            return created;
        });
        if (p == null) {
            return;
        }
        RiskGate.Outcome r = risk.check(new RiskRequest(id, p.merchantId, p.amountMinor, p.currency, p.cardToken),
                clock.instant());
        sleeper.sleep(java.time.Duration.ofNanos(r.waitedMicros() * 1000));
        p.risk = r.decision() + (r.fallback() ? " (fallback)" : "") + ": " + r.reason();
        if (r.decision() == RiskDecision.DECLINE) {
            finish(p, null, null, "risk_declined");
            return;
        }
        if (r.decision() == RiskDecision.REVIEW) {
            db.transaction(tx -> {
                tx.send("PaymentHeld", p.orderId, Map.of("reason", "risk review: " + r.reason()));
                p.status = Status.IN_REVIEW;
                return null;
            });
            return;
        }
        charge(p);
    }

    private void charge(Payment p) {
        RoutedCharge routed = router.charge(new ChargeRequest(p.paymentId, p.amountMinor, p.currency, p.cardToken),
                clock, sleeper);
        p.trail.addAll(routed.trail());
        switch (routed.status()) {
            case SUCCEEDED -> finish(p, routed.charge(), routed.psp(), null);
            case DECLINED -> finish(p, null, null, "card_declined");
            case FAILED -> finish(p, null, null, "no provider could take the payment");
            case UNKNOWN -> db.transaction(tx -> {
                p.psp = routed.psp();
                p.status = Status.UNKNOWN;
                return null;
            });
        }
    }

    /** Tx 2: ledger, payment row and outbox message commit together. */
    private void finish(Payment p, ProviderCharge charge, String psp, String failure) {
        db.transaction(tx -> {
            if (p.status != Status.PROCESSING && p.status != Status.UNKNOWN && p.status != Status.IN_REVIEW) {
                return null;
            }
            if (charge != null) {
                ledger.capture(p.paymentId, charge.chargeId(), p.merchantId, p.currency, p.amountMinor,
                        fees.feeFor(p.amountMinor));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("paymentId", p.paymentId);
                data.put("psp", psp);
                data.put("chargeId", charge.chargeId());
                tx.send("PaymentCaptured", p.orderId, data);
                p.psp = psp;
                p.chargeId = charge.chargeId();
                p.status = Status.SUCCEEDED;
            } else {
                tx.send("PaymentFailed", p.orderId, Map.of("reason", failure));
                p.status = Status.FAILED;
                p.trail.add("failed: " + failure);
            }
            return null;
        });
    }

    /**
     * Charges a payment the risk review approved.
     *
     * @param orderId the order
     */
    public void approveReview(String orderId) {
        Payment p = payment(paymentIdFor(orderId));
        if (p.status == Status.IN_REVIEW) {
            p.trail.add("review approved");
            charge(p);
        }
    }

    /**
     * The sweeper: asks the pinned provider about every UNKNOWN payment. Charged: capture
     * and confirm. Never processed (the key is now closed): fail, nothing was charged.
     * Status API still down: leave it for the next run.
     *
     * @return payments resolved
     */
    public int resolveUnknown() {
        int resolved = 0;
        List<Payment> unknown = db.transaction(tx -> payments.values().stream()
                .filter(p -> p.status == Status.UNKNOWN).toList());
        for (Payment p : unknown) {
            Optional<ProviderCharge> found;
            try {
                found = router.statusOf(p.psp, p.paymentId, clock.instant());
            } catch (ProviderUnavailableException stillDown) {
                p.trail.add("sweeper: " + p.psp + " status API still down");
                continue;
            }
            if (found.isPresent() && found.get().status() == ChargeStatus.SUCCEEDED) {
                p.trail.add("sweeper: " + p.psp + " says charged " + found.get().chargeId());
                finish(p, found.get(), p.psp, null);
            } else {
                p.trail.add("sweeper: " + p.psp + (found.isPresent() ? " says declined" : " never processed it"));
                finish(p, null, null, found.isPresent() ? "card_declined" : "never processed");
            }
            resolved++;
        }
        return resolved;
    }

    private void onRefundRequested(Message m) {
        String id = paymentIdFor(m.orderId());
        Payment p = db.transaction(tx -> tx.firstDelivery(m) ? payments.get(id) : null);
        if (p == null || p.status != Status.SUCCEEDED) {
            return;
        }
        ProviderRefund refund = router.provider(p.psp).refund("refund_" + id, p.chargeId, p.amountMinor,
                clock.instant());
        db.transaction(tx -> {
            if (p.status != Status.SUCCEEDED) {
                return null;
            }
            ledger.refund(p.paymentId, refund.refundId(), p.merchantId, p.currency, p.amountMinor);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("refundId", refund.refundId());
            data.put("amountMinor", p.amountMinor);
            tx.send("PaymentRefunded", p.orderId, data);
            p.status = Status.REFUNDED;
            p.trail.add("refunded " + refund.refundId() + " (compensation)");
            return null;
        });
    }

    /**
     * @param paymentId a payment
     * @return the payment
     */
    public Payment payment(String paymentId) {
        return db.transaction(tx -> {
            Payment p = payments.get(paymentId);
            if (p == null) {
                throw new NoSuchElementException("no payment " + paymentId);
            }
            return p;
        });
    }

    /**
     * @param orderId an order
     * @return its payment, if one was created
     */
    public Optional<Payment> paymentForOrder(String orderId) {
        return db.transaction(tx -> Optional.ofNullable(payments.get(paymentIdFor(orderId))));
    }

    /** @return payments by status */
    public Map<Status, Long> countByStatus() {
        return db.transaction(tx -> {
            Map<Status, Long> out = new TreeMap<>();
            for (Status s : Status.values()) {
                out.put(s, 0L);
            }
            payments.values().forEach(p -> out.merge(p.status, 1L, Long::sum));
            return out;
        });
    }
}
