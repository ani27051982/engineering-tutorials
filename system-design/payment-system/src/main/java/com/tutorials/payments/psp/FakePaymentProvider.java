package com.tutorials.payments.psp;

import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.support.Sleeper;
import com.tutorials.payments.webhook.WebhookSigner;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An in-memory PSP whose failures are scripted, so every retry path is testable
 * (example 3).
 *
 * <p>Each call to {@link #charge} consumes the next {@link Behavior} from the script
 * (default {@code OK} when the script is empty). Like real providers it deduplicates on the
 * idempotency key: once a key has been processed, every later charge with that key returns
 * the original charge, whatever the script says. That is what makes "retry after a
 * timeout" safe.
 *
 * <p>Fees in the settlement report: 2.0% + 20 minor units per successful charge (an
 * illustrative rate), nothing on refunds.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePaymentProvider implements PaymentProvider {

    /** What the next charge call does. */
    public enum Behavior {
        /** Process it and answer: succeeded. */
        OK,
        /** Process it and answer: declined ({@code card_declined}). */
        DECLINE,
        /** Refuse before processing (503): nothing charged. */
        UNAVAILABLE,
        /** Never reached the processor (network dropped the request), then the client timed out. */
        TIMEOUT_BEFORE_PROCESSING,
        /** Charged the card, but the answer was lost and the client timed out. */
        TIMEOUT_AFTER_PROCESSING
    }

    private final Clock clock;
    private final WebhookSigner signer;
    private final Sleeper sleeper;
    private final Duration clientTimeout;
    private final Deque<Behavior> script = new ArrayDeque<>();
    private final Map<String, ProviderCharge> byKey = new LinkedHashMap<>();
    private final Map<String, ProviderCharge> byId = new LinkedHashMap<>();
    private final Map<String, ProviderRefund> refundsByKey = new LinkedHashMap<>();
    private int calls;

    /**
     * A provider whose timeouts cost no time.
     *
     * @param clock  injected clock (charge times, webhook timestamps)
     * @param signer signs the webhooks this provider sends
     */
    public FakePaymentProvider(Clock clock, WebhookSigner signer) {
        this(clock, signer, d -> { }, Duration.ZERO);
    }

    /**
     * A provider whose timeouts take {@code clientTimeout}, as a real client blocks for its
     * whole timeout before giving up. Pass {@code manualClock::advance} as the sleeper.
     *
     * @param clock         injected clock
     * @param signer        signs the webhooks this provider sends
     * @param sleeper       spends the time of a timeout
     * @param clientTimeout how long the caller waits before a timeout
     */
    public FakePaymentProvider(Clock clock, WebhookSigner signer, Sleeper sleeper, Duration clientTimeout) {
        this.clock = clock;
        this.signer = signer;
        this.sleeper = sleeper;
        this.clientTimeout = clientTimeout;
    }

    /**
     * Appends behaviours for the next charge calls.
     *
     * @param behaviors in call order
     * @return this
     */
    public synchronized FakePaymentProvider script(Behavior... behaviors) {
        script.addAll(List.of(behaviors));
        return this;
    }

    @Override
    public synchronized ProviderCharge charge(ChargeRequest request) {
        calls++;
        ProviderCharge existing = byKey.get(request.idempotencyKey());
        Behavior b = script.isEmpty() ? Behavior.OK : script.removeFirst();
        if (existing != null && b != Behavior.UNAVAILABLE && b != Behavior.TIMEOUT_BEFORE_PROCESSING) {
            if (b == Behavior.TIMEOUT_AFTER_PROCESSING) {
                throw timeout(request);
            }
            return existing; // a repeated key: the original answer, no second charge
        }
        switch (b) {
            case UNAVAILABLE -> throw new ProviderUnavailableException("provider returned 503");
            case TIMEOUT_BEFORE_PROCESSING -> throw timeout(request);
            default -> {
                // OK, DECLINE and TIMEOUT_AFTER_PROCESSING all reach the processor.
            }
        }
        boolean declined = b == Behavior.DECLINE;
        ProviderCharge charge = new ProviderCharge("ch_" + (byId.size() + 1), request.idempotencyKey(),
                declined ? ChargeStatus.DECLINED : ChargeStatus.SUCCEEDED, request.amountMinor(), request.currency(),
                declined ? "card_declined" : null, clock.instant());
        byKey.put(request.idempotencyKey(), charge);
        byId.put(charge.chargeId(), charge);
        if (b == Behavior.TIMEOUT_AFTER_PROCESSING) {
            throw timeout(request);
        }
        return charge;
    }

    private ProviderTimeoutException timeout(ChargeRequest request) {
        sleeper.sleep(clientTimeout); // the caller waited this long for an answer that never came
        return new ProviderTimeoutException("charge " + request.idempotencyKey() + " timed out after "
                + clientTimeout.toMillis() + " ms");
    }

    @Override
    public synchronized Optional<ProviderCharge> lookup(String idempotencyKey) {
        return Optional.ofNullable(byKey.get(idempotencyKey));
    }

    @Override
    public synchronized ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor) {
        ProviderRefund existing = refundsByKey.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        ProviderCharge charge = byId.get(chargeId);
        if (charge == null || charge.status() != ChargeStatus.SUCCEEDED) {
            throw new IllegalArgumentException("no successful charge " + chargeId);
        }
        long already = refundsByKey.values().stream().filter(r -> r.chargeId().equals(chargeId))
                .mapToLong(ProviderRefund::amountMinor).sum();
        if (amountMinor <= 0 || already + amountMinor > charge.amountMinor()) {
            throw new IllegalArgumentException("refund exceeds the charge");
        }
        ProviderRefund refund = new ProviderRefund("re_" + (refundsByKey.size() + 1), chargeId, amountMinor,
                charge.currency(), clock.instant());
        refundsByKey.put(idempotencyKey, refund);
        return refund;
    }

    @Override
    public synchronized List<SettlementLine> settlementReport() {
        List<SettlementLine> lines = new ArrayList<>();
        for (ProviderCharge c : byId.values()) {
            if (c.status() == ChargeStatus.SUCCEEDED) {
                lines.add(new SettlementLine(c.chargeId(), c.idempotencyKey(), SettlementLine.Type.CHARGE,
                        c.amountMinor(), fee(c.amountMinor()), c.currency()));
            }
        }
        for (ProviderRefund r : refundsByKey.values()) {
            lines.add(new SettlementLine(r.refundId(), byId.get(r.chargeId()).idempotencyKey(),
                    SettlementLine.Type.REFUND, r.amountMinor(), 0, r.currency()));
        }
        return lines;
    }

    /**
     * A signed webhook announcing a charge's outcome, as the provider would POST it.
     *
     * @param eventId  unique event id (providers may deliver the same event more than once)
     * @param chargeId the charge
     * @return {payload, signature header}
     */
    public synchronized String[] webhookFor(String eventId, String chargeId) {
        ProviderCharge c = byId.get(chargeId);
        if (c == null) {
            throw new IllegalArgumentException("no charge " + chargeId);
        }
        String type = c.status() == ChargeStatus.SUCCEEDED ? "charge.succeeded" : "charge.failed";
        String payload = "{\"id\":\"" + eventId + "\",\"type\":\"" + type + "\",\"chargeId\":\"" + c.chargeId()
                + "\",\"paymentId\":\"" + c.idempotencyKey() + "\",\"amountMinor\":" + c.amountMinor()
                + ",\"currency\":\"" + c.currency() + "\"}";
        return new String[] {payload, signer.header(payload, clock.instant().getEpochSecond())};
    }

    /**
     * The provider's processing fee on a charge.
     *
     * @param amountMinor charge amount
     * @return 2.0% (rounded half up) + 20
     */
    public static long fee(long amountMinor) {
        return (amountMinor * 200 + 5_000) / 10_000 + 20;
    }

    /** @return charge calls received, including failed ones */
    public synchronized int calls() {
        return calls;
    }

    /** @return charges actually created (succeeded or declined) */
    public synchronized int chargesCreated() {
        return byId.size();
    }

    /** @return successful charges: how often a card was actually debited */
    public synchronized long successfulCharges() {
        return byId.values().stream().filter(c -> c.status() == ChargeStatus.SUCCEEDED).count();
    }
}
