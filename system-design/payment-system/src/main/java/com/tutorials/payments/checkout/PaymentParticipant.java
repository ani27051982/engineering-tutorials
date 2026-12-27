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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The payment step of the checkout saga: risk check, routed charge, ledger capture.
 *
 * <p>Local transactions around the provider call, never one that contains it: a database
 * transaction must not stay open for a 10-second provider timeout.
 * <ol>
 *   <li>tx 1: inbox check, then create the payment as {@code PROCESSING} (the durable
 *       intent: if the process dies during the call, the sweeper finds it);</li>
 *   <li>risk check within its budget, then the router (outside any transaction); before each
 *       call the provider's name is written to the payment row, so that the sweeper knows
 *       whom to ask;</li>
 *   <li>tx 2: post the capture to the merchant's ledger shard, mark the payment and write
 *       {@code PaymentCaptured} to the outbox, together. The payment row lives with the
 *       merchant's shard in production, so this is one database transaction.</li>
 * </ol>
 * A refund (the compensation) has the same shape: tx 1 records {@code REFUNDING}, then the
 * provider is called with a fixed key, then tx 2 books it. Whatever stops in between, a
 * crash or an API that is down, is found by {@link #resolveUnknown} and carried on.
 *
 * <p>The payment id is {@code pay_<orderId>}: one payment per order, whatever is redelivered.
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
        /** Recorded, being charged; when that takes too long the sweeper takes it over. */
        PROCESSING,
        /** Held by the risk check. */
        IN_REVIEW,
        /** Charged and captured in the ledger. */
        SUCCEEDED,
        /** Not charged (declined, refused, risk). */
        FAILED,
        /** A provider was called and has not said what happened; pinned to it. */
        UNKNOWN,
        /** Charged, its refund was asked for and is not confirmed yet. */
        REFUNDING,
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
        private volatile Status status = Status.PROCESSING;
        private volatile String psp;
        private volatile String chargeId;
        private volatile String risk;
        /** When the current step began: a PROCESSING payment that stands still has lost its process. */
        private Instant stepAt;
        private final List<String> trail = new CopyOnWriteArrayList<>(); // read while the saga appends

        Payment(String paymentId, Message m, Instant now) {
            this.stepAt = now;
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

        /** Appends a step the trail does not have yet: a sweeper may fail in the same way every 5 s for hours. */
        private void note(String step) {
            if (!trail.contains(step)) {
                trail.add(step);
            }
        }

        /** @return the provider that holds the charge, is being called, or that an UNKNOWN payment is pinned to */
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

    /**
     * How long one step may take before the sweeper takes the payment over: far more than the
     * longest provider call with its status queries (about 14 s with a 10 s timeout).
     */
    public static final Duration ABANDONED_AFTER = Duration.ofMinutes(1);

    /** Stops the router: the sweeper has taken this payment over, so nothing more may be sent. */
    private static final class TakenOver extends RuntimeException {
        private static final long serialVersionUID = 1L;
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
            Payment created = new Payment(id, m, clock.instant());
            payments.put(id, created);
            return created;
        });
        if (p == null) {
            return;
        }
        if (fees.feeFor(p.amountMinor) >= p.amountMinor) {
            finish(p, null, null, "the amount does not cover our fee"); // a capture the ledger would refuse
            return;
        }
        RiskGate.Outcome r = risk.check(new RiskRequest(id, p.merchantId, p.amountMinor, p.currency, p.cardToken),
                clock.instant());
        sleeper.sleep(Duration.ofNanos(r.waitedMicros() * 1000));
        p.risk = r.decision() + (r.fallback() ? " (fallback)" : "") + ": " + r.reason();
        if (r.decision() == RiskDecision.DECLINE) {
            finish(p, null, null, "risk_declined");
            return;
        }
        if (r.decision() == RiskDecision.REVIEW) {
            db.transaction(tx -> {
                if (p.status == Status.PROCESSING) { // else the sweeper has taken it over and settled it
                    tx.send("PaymentHeld", p.orderId, Map.of("reason", "risk review: " + r.reason()));
                    p.status = Status.IN_REVIEW;
                }
                return null;
            });
            return;
        }
        charge(p);
    }

    private void charge(Payment p) {
        RoutedCharge routed;
        try {
            routed = router.charge(new ChargeRequest(p.paymentId, p.amountMinor, p.currency, p.cardToken),
                    clock, sleeper, psp -> recordCall(p, psp));
        } catch (TakenOver sweeperHasIt) {
            return;
        }
        p.trail.addAll(routed.trail());
        switch (routed.status()) {
            case SUCCEEDED -> finish(p, routed.charge(), routed.psp(), null);
            case DECLINED -> finish(p, null, null, "card_declined");
            case FAILED -> finish(p, null, null, "no provider could take the payment");
            case UNKNOWN -> db.transaction(tx -> {
                if (p.status == Status.PROCESSING) {
                    p.psp = routed.psp();
                    p.status = Status.UNKNOWN;
                }
                return null;
            });
        }
    }

    /**
     * Writes down whom we are about to call, before the call: after a crash this is the one
     * provider that may hold a charge (the router leaves a provider only once it is certain
     * that nothing was charged there).
     */
    private void recordCall(Payment p, String psp) {
        db.transaction(tx -> {
            if (p.status != Status.PROCESSING) {
                throw new TakenOver();
            }
            p.psp = psp;
            p.stepAt = clock.instant();
            return null;
        });
    }

    /** Tx 2: ledger, payment row and outbox message commit together. */
    private void finish(Payment p, ProviderCharge charge, String psp, String failure) {
        db.transaction(tx -> {
            if (p.status != Status.PROCESSING && p.status != Status.UNKNOWN) {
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
                p.psp = null;
                p.status = Status.FAILED;
                p.trail.add("failed: " + failure);
            }
            return null;
        });
    }

    /**
     * Charges a payment the risk review approved. Approving twice charges once: the payment
     * leaves the review before the provider is called.
     *
     * @param orderId the order
     */
    public void approveReview(String orderId) {
        Payment p = payment(paymentIdFor(orderId));
        boolean mine = db.transaction(tx -> {
            if (p.status != Status.IN_REVIEW) {
                return false;
            }
            p.status = Status.PROCESSING;
            p.stepAt = clock.instant();
            p.trail.add("review approved");
            return true;
        });
        if (mine) {
            charge(p);
        }
    }

    /**
     * The sweeper: finishes every payment that was left halfway.
     * <ul>
     *   <li>PROCESSING for longer than {@link #ABANDONED_AFTER}: the process that was charging
     *       it is gone (or so slow that it must not send anything more). It becomes UNKNOWN,
     *       pinned to the provider that was being called.</li>
     *   <li>UNKNOWN: ask the pinned provider. Charged: capture and confirm. Never processed
     *       (the key is now closed), or no provider had been called yet: fail, nothing was
     *       charged. Status API still down: leave it for the next run.</li>
     *   <li>REFUNDING: ask for the refund again, with the same key.</li>
     * </ul>
     * A payment that cannot be finished now never keeps the others from being looked at.
     *
     * @return payments settled
     */
    public int resolveUnknown() {
        List<Payment> halfway = db.transaction(tx -> {
            Instant abandoned = clock.instant().minus(ABANDONED_AFTER);
            List<Payment> found = new ArrayList<>();
            for (Payment p : payments.values()) {
                if (p.status == Status.PROCESSING && !p.stepAt.isAfter(abandoned)) {
                    p.trail.add("sweeper: charging was interrupted");
                    p.status = Status.UNKNOWN; // from here on recordCall lets the old attempt send nothing
                }
                if (p.status == Status.UNKNOWN || p.status == Status.REFUNDING) {
                    found.add(p);
                }
            }
            return found;
        });
        int settled = 0;
        for (Payment p : halfway) {
            try {
                if (p.status == Status.REFUNDING ? refund(p) : resolve(p)) {
                    settled++;
                }
            } catch (RuntimeException e) {
                p.note("sweeper: " + e);
            }
        }
        return settled;
    }

    private boolean resolve(Payment p) {
        String psp = p.psp;
        if (psp == null) {
            finish(p, null, null, "interrupted before any provider was called");
            return true;
        }
        Optional<ProviderCharge> found;
        try {
            found = router.statusOf(psp, p.paymentId, clock.instant());
        } catch (ProviderUnavailableException stillDown) {
            p.note("sweeper: " + psp + " status API still down");
            return false;
        }
        if (found.isPresent() && found.get().status() == ChargeStatus.SUCCEEDED) {
            p.note("sweeper: " + psp + " says charged " + found.get().chargeId());
            finish(p, found.get(), psp, null);
        } else {
            p.trail.add("sweeper: " + psp + (found.isPresent() ? " says declined" : " never processed it"));
            finish(p, null, null, found.isPresent() ? "card_declined" : "never processed");
        }
        return true;
    }

    /** Tx 1 of the compensation: the wish to refund is recorded before the provider is asked. */
    private void onRefundRequested(Message m) {
        String id = paymentIdFor(m.orderId());
        Payment p = db.transaction(tx -> {
            Payment charged = payments.get(id);
            if (!tx.firstDelivery(m) || charged == null || charged.status != Status.SUCCEEDED) {
                return null;
            }
            charged.status = Status.REFUNDING;
            return charged;
        });
        if (p != null) {
            refund(p);
        }
    }

    /**
     * Asks the provider for the refund and books it. Safe to repeat: the key is the same, so
     * the provider refunds once, and tx 2 books it once.
     *
     * @return true if the refund is confirmed; false leaves the payment to the sweeper
     */
    private boolean refund(Payment p) {
        ProviderRefund refund;
        try {
            refund = router.provider(p.psp).refund("refund_" + p.paymentId, p.chargeId, p.amountMinor,
                    clock.instant());
        } catch (RuntimeException notNow) {
            p.note("refund not confirmed by " + p.psp + ", the sweeper asks again: " + notNow.getMessage());
            return false;
        }
        db.transaction(tx -> {
            if (p.status != Status.REFUNDING) {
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
        return true;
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
