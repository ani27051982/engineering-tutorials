package integration;

import com.tutorials.payments.PaymentService;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.psp.PaymentProvider;
import com.tutorials.payments.support.ManualClock;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/**
 * A fully wired, deterministic payment system: manual clock, scripted provider whose
 * timeouts take 10 s of clock time, and retries that sleep by advancing the clock.
 *
 * @author Animesh Kumar Dubey
 */
final class World {

    static final Instant START = Instant.parse("2026-05-01T09:00:00Z");
    static final String SECRET = "whsec_test";
    static final Duration CLIENT_TIMEOUT = Duration.ofSeconds(10);

    final ManualClock clock = new ManualClock(START);
    final FakePaymentProvider psp = new FakePaymentProvider(clock, new WebhookSigner(SECRET), clock::advance,
            CLIENT_TIMEOUT);
    final PaymentService service;

    World() {
        this(p -> p);
    }

    /** @param wrap lets a scenario put a wrapper (say, a tampered report) between service and provider */
    World(Function<PaymentProvider, PaymentProvider> wrap) {
        service = new PaymentService(clock, wrap.apply(psp), clock::advance, RetryPolicy.DEFAULT, FeeSchedule.DEFAULT,
                new WebhookVerifier(List.of(SECRET), clock, WebhookVerifier.DEFAULT_TOLERANCE));
    }

    static PaymentRequest request(long amountMinor) {
        return new PaymentRequest("m_coffee", amountMinor, "USD", "tok_visa");
    }

    /** @return milliseconds since {@link #START} */
    long elapsedMillis() {
        return Duration.between(START, clock.instant()).toMillis();
    }
}
