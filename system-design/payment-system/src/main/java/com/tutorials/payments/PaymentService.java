package com.tutorials.payments;

import com.tutorials.payments.idempotency.IdempotencyStore;
import com.tutorials.payments.idempotency.IdempotentResult;
import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.ChargeAttempt;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.IllegalPaymentTransitionException;
import com.tutorials.payments.payment.Payment;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.PaymentStatus;
import com.tutorials.payments.payment.PaymentView;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.PaymentProvider;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.psp.ProviderTimeoutException;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.reconciliation.ReconciliationReport;
import com.tutorials.payments.reconciliation.Reconciler;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.support.Sleeper;
import com.tutorials.payments.webhook.WebhookEvent;
import com.tutorials.payments.webhook.WebhookOutcome;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The composition root: idempotent payment API, provider calls with retries, the ledger,
 * webhooks and reconciliation, on one injected clock (examples 1-5 together).
 *
 * <p>The order of a payment is deliberate:
 * <ol>
 *   <li>claim the idempotency key (a concurrent retry is refused, a later one replayed);</li>
 *   <li>record the payment ({@code CREATED -> PROCESSING}) <em>before</em> calling the
 *       provider, so a crash mid-call leaves a row to resolve, not a charge nobody knows about;</li>
 *   <li>call the provider with the payment id as <em>its</em> idempotency key, retrying
 *       timeouts and 503s with back-off: the provider deduplicates, so a retry never charges twice;</li>
 *   <li>on success, move to {@code SUCCEEDED} and post the capture to the ledger in the same
 *       step; on decline, {@code FAILED}; if every attempt timed out, {@code UNKNOWN}, to be
 *       resolved by a lookup or a webhook, never guessed.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentService {

    private final Clock clock;
    private final PaymentProvider provider;
    private final Sleeper sleeper;
    private final RetryPolicy retry;
    private final FeeSchedule fees;
    private final WebhookVerifier verifier;
    private final Ledger ledger;
    private final IdempotencyStore idempotency;
    private final Map<String, Payment> payments = new ConcurrentHashMap<>();
    private final Set<String> seenEvents = new HashSet<>();
    private final Set<String> settled = new HashSet<>();
    private final AtomicLong ids = new AtomicLong();

    /**
     * @param clock    injected clock
     * @param provider the PSP
     * @param sleeper  waits between retries ({@code clock::advance} in tests)
     * @param retry    retry policy
     * @param fees     our platform fee
     * @param verifier checks webhook signatures
     */
    public PaymentService(Clock clock, PaymentProvider provider, Sleeper sleeper, RetryPolicy retry,
                          FeeSchedule fees, WebhookVerifier verifier) {
        this.clock = clock;
        this.provider = provider;
        this.sleeper = sleeper;
        this.retry = retry;
        this.fees = fees;
        this.verifier = verifier;
        this.ledger = new Ledger(clock);
        this.idempotency = new IdempotencyStore(clock, Duration.ofHours(24));
    }

    // ---------------------------------------------------------------- payments

    /**
     * Creates and charges a payment, at most once per idempotency key.
     *
     * @param idempotencyKey the client's key for this purchase
     * @param request        what to charge
     * @return the payment as of the first call, and whether this was a replay
     */
    public IdempotentResult<PaymentView> createPayment(String idempotencyKey, PaymentRequest request) {
        // Keys are scoped per merchant: two merchants may pick the same key.
        String scoped = request.merchantId() + "/payments/" + idempotencyKey;
        return idempotency.execute(scoped, request.fingerprint(), () -> {
            Payment p = new Payment("pay_" + ids.incrementAndGet(), request, clock.instant());
            payments.put(p.id(), p);
            p.moveTo(PaymentStatus.PROCESSING, clock.instant(), "sent to provider");
            chargeWithRetries(p);
            return p.view();
        });
    }

    private void chargeWithRetries(Payment p) {
        PaymentRequest r = p.request();
        ChargeRequest call = new ChargeRequest(p.id(), r.amountMinor(), r.currency(), r.cardToken());
        boolean mayHaveCharged = false;
        for (int attempt = 1; attempt <= retry.maxAttempts(); attempt++) {
            Instant at = clock.instant();
            try {
                ProviderCharge charge = provider.charge(call);
                p.recordAttempt(new ChargeAttempt(attempt, at, charge.status().name().toLowerCase(), 0));
                applyCharge(p, charge, "provider answered");
                return;
            } catch (ProviderTimeoutException timeout) {
                // The request may have reached the provider: from now on "failed" would be a guess.
                mayHaveCharged = true;
                p.recordAttempt(new ChargeAttempt(attempt, at, "timeout", 0));
            } catch (ProviderUnavailableException unavailable) {
                p.recordAttempt(new ChargeAttempt(attempt, at, "unavailable", 0));
            }
            if (attempt < retry.maxAttempts()) {
                Duration wait = retry.backoff(attempt);
                p.setBackoffOfLastAttempt(wait.toMillis());
                sleeper.sleep(wait);
            }
        }
        synchronized (p) {
            if (mayHaveCharged) {
                p.setFailureReason("no answer after " + retry.maxAttempts() + " attempts");
                p.moveTo(PaymentStatus.UNKNOWN, clock.instant(), "outcome unknown: resolve by lookup or webhook");
            } else {
                p.setFailureReason("provider unavailable");
                p.moveTo(PaymentStatus.FAILED, clock.instant(), "provider unavailable, nothing charged");
            }
        }
    }

    /**
     * Applies a provider answer exactly once: the transition into SUCCEEDED and the ledger
     * capture happen together under the payment's lock.
     */
    private boolean applyCharge(Payment p, ProviderCharge charge, String source) {
        synchronized (p) {
            PaymentStatus s = p.status();
            if (s != PaymentStatus.PROCESSING && s != PaymentStatus.UNKNOWN) {
                return false;
            }
            p.setProviderChargeId(charge.chargeId());
            if (charge.status() == ChargeStatus.SUCCEEDED) {
                p.setFailureReason(null);
                p.moveTo(PaymentStatus.SUCCEEDED, clock.instant(), source + ": " + charge.chargeId());
                postCapture(p, charge);
            } else {
                p.setFailureReason(charge.declineCode());
                p.moveTo(PaymentStatus.FAILED, clock.instant(), source + ": " + charge.declineCode());
            }
            return true;
        }
    }

    private void postCapture(Payment p, ProviderCharge charge) {
        String cur = charge.currency();
        openAccounts(cur);
        long amount = charge.amountMinor();
        long fee = fees.feeFor(amount);
        ledger.post("CAPTURE", p.id(), charge.chargeId(), List.of(
                Entry.debit(Accounts.pspReceivable(cur), amount),
                Entry.credit(Accounts.merchantPayable(cur), amount - fee),
                Entry.credit(Accounts.feeRevenue(cur), fee)));
    }

    private void openAccounts(String cur) {
        ledger.open(Accounts.pspReceivable(cur), AccountType.ASSET, cur);
        ledger.open(Accounts.merchantPayable(cur), AccountType.LIABILITY, cur);
        ledger.open(Accounts.feeRevenue(cur), AccountType.REVENUE, cur);
        ledger.open(Accounts.cash(cur), AccountType.ASSET, cur);
        ledger.open(Accounts.pspFees(cur), AccountType.EXPENSE, cur);
    }

    /**
     * Settles a payment in {@code UNKNOWN} by asking the provider what happened.
     *
     * @param paymentId the payment
     * @return the payment after the lookup
     */
    public PaymentView resolve(String paymentId) {
        Payment p = payment(paymentId);
        if (p.status() != PaymentStatus.UNKNOWN) {
            return p.view();
        }
        Optional<ProviderCharge> found = provider.lookup(p.id());
        if (found.isPresent()) {
            applyCharge(p, found.get(), "lookup");
        } else {
            synchronized (p) {
                if (p.status() == PaymentStatus.UNKNOWN) {
                    // Safe only because the provider deduplicates on our key: if the lost
                    // request ever arrives, a retry with this key returns it instead of a new charge.
                    p.setFailureReason("provider has no charge for " + p.id());
                    p.moveTo(PaymentStatus.FAILED, clock.instant(), "lookup: never reached the provider");
                }
            }
        }
        return p.view();
    }

    /**
     * Refunds part or all of a payment, at most once per idempotency key.
     *
     * @param idempotencyKey the client's key for this refund
     * @param paymentId      the payment
     * @param amountMinor    amount to refund
     * @return the payment after the refund, and whether this was a replay
     */
    public IdempotentResult<PaymentView> refund(String idempotencyKey, String paymentId, long amountMinor) {
        Payment p = payment(paymentId);
        String scoped = p.request().merchantId() + "/refunds/" + idempotencyKey;
        return idempotency.execute(scoped, IdempotencyStore.fingerprint(paymentId, amountMinor), () -> {
            synchronized (p) {
                PaymentStatus s = p.status();
                if (s != PaymentStatus.SUCCEEDED && s != PaymentStatus.PARTIALLY_REFUNDED) {
                    throw new IllegalPaymentTransitionException(p.id(), s, PaymentStatus.REFUNDED);
                }
                long left = p.request().amountMinor() - p.refundedMinor();
                if (amountMinor <= 0 || amountMinor > left) {
                    throw new IllegalArgumentException("refund must be between 1 and " + left);
                }
                ProviderRefund refund = provider.refund(scoped, p.providerChargeId(), amountMinor);
                String cur = p.request().currency();
                ledger.post("REFUND", p.id(), refund.refundId(), List.of(
                        Entry.debit(Accounts.merchantPayable(cur), amountMinor),
                        Entry.credit(Accounts.pspReceivable(cur), amountMinor)));
                p.addRefunded(amountMinor);
                boolean full = p.refundedMinor() == p.request().amountMinor();
                p.moveTo(full ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED, clock.instant(),
                        refund.refundId() + " " + amountMinor);
                return p.view();
            }
        });
    }

    // ---------------------------------------------------------------- webhooks

    /**
     * Verifies, deduplicates and applies a provider webhook.
     *
     * @param rawBody body exactly as received
     * @param header  signature header
     * @return what it did
     * @throws com.tutorials.payments.webhook.WebhookVerificationException if the signature or age is wrong
     */
    public WebhookOutcome handleWebhook(String rawBody, String header) {
        verifier.verify(rawBody, header); // before parsing: never act on unauthenticated input
        WebhookEvent event = WebhookEvent.parse(rawBody);
        synchronized (seenEvents) {
            if (!seenEvents.add(event.id())) {
                return WebhookOutcome.DUPLICATE_EVENT;
            }
        }
        Payment p = payment(event.paymentId());
        boolean succeeded = event.type().equals("charge.succeeded");
        ProviderCharge charge = new ProviderCharge(event.chargeId(), event.paymentId(),
                succeeded ? ChargeStatus.SUCCEEDED : ChargeStatus.DECLINED, event.amountMinor(), event.currency(),
                succeeded ? null : "card_declined", clock.instant());
        if (applyCharge(p, charge, "webhook " + event.id())) {
            return WebhookOutcome.APPLIED;
        }
        PaymentStatus s = p.status();
        boolean agrees = succeeded ? s != PaymentStatus.FAILED : s == PaymentStatus.FAILED;
        return agrees ? WebhookOutcome.ALREADY_KNOWN : WebhookOutcome.CONFLICT;
    }

    // ---------------------------------------------------------------- reconciliation

    /**
     * Reconciles the ledger against the provider's settlement report and books the
     * settlement of every matched line not booked before.
     *
     * @param cutoff ledger rows posted after this are pending, not missing
     * @return the report
     */
    public ReconciliationReport reconcile(Instant cutoff) {
        List<SettlementLine> report = provider.settlementReport();
        ReconciliationReport result = Reconciler.reconcile(ledger.journal(), Accounts::pspReceivable, report, cutoff);
        Set<String> ok = new HashSet<>(result.matched());
        for (SettlementLine line : report) {
            if (!ok.contains(line.externalId())) {
                continue;
            }
            synchronized (settled) {
                if (!settled.add(line.externalId())) {
                    continue; // settlement is booked once, however often we reconcile
                }
            }
            String cur = line.currency();
            if (line.type() == SettlementLine.Type.CHARGE) {
                ledger.post("SETTLEMENT", line.reference(), line.externalId(), List.of(
                        Entry.debit(Accounts.cash(cur), line.grossMinor() - line.feeMinor()),
                        Entry.debit(Accounts.pspFees(cur), line.feeMinor()),
                        Entry.credit(Accounts.pspReceivable(cur), line.grossMinor())));
            } else {
                ledger.post("SETTLEMENT", line.reference(), line.externalId(), List.of(
                        Entry.debit(Accounts.pspReceivable(cur), line.grossMinor()),
                        Entry.credit(Accounts.cash(cur), line.grossMinor())));
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- queries

    /**
     * @param paymentId the payment
     * @return the payment
     * @throws NoSuchElementException if unknown
     */
    public Payment payment(String paymentId) {
        Payment p = payments.get(paymentId);
        if (p == null) {
            throw new NoSuchElementException("no payment " + paymentId);
        }
        return p;
    }

    /** @return all payments by id */
    public Map<String, Payment> payments() {
        return new TreeMap<>(payments);
    }

    /** @return the ledger */
    public Ledger ledger() {
        return ledger;
    }

    /**
     * @param reference a payment id
     * @return its ledger transactions
     */
    public List<LedgerTransaction> transactionsFor(String reference) {
        return ledger.transactionsFor(reference);
    }
}
