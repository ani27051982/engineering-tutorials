package com.tutorials.payments;

import com.tutorials.payments.http.PaymentHttpServer;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.support.Sleeper;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Starts the payment service, wired to the fake provider, on port 8085 (or the port given
 * as the first argument): {@code java -cp target/classes com.tutorials.payments.PaymentApplication}.
 *
 * <p>The webhook secret here is a demo value; a real one comes from a secret store.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentApplication {

    /** Demo-only webhook secret shared by the fake provider and the verifier. */
    static final String DEMO_WEBHOOK_SECRET = "whsec_demo_only";

    private PaymentApplication() {
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8085;
        Clock clock = Clock.systemUTC();
        FakePaymentProvider provider = new FakePaymentProvider(clock, new WebhookSigner(DEMO_WEBHOOK_SECRET),
                Sleeper.THREAD, Duration.ofMillis(500));
        PaymentService service = new PaymentService(clock, provider, Sleeper.THREAD, RetryPolicy.DEFAULT,
                FeeSchedule.DEFAULT,
                new WebhookVerifier(List.of(DEMO_WEBHOOK_SECRET), clock, WebhookVerifier.DEFAULT_TOLERANCE));
        PaymentHttpServer server = new PaymentHttpServer(port, service, provider, clock);
        server.start();
        System.out.println("payment system listening on http://127.0.0.1:" + server.port());
    }
}
