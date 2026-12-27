package com.tutorials.payments;

import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.http.Json;
import com.tutorials.payments.http.PaymentHttpServer;
import com.tutorials.payments.metrics.Metrics;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.support.Sleeper;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Starts the payment service on port 18021 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.payments.PaymentApplication}.
 *
 * <p>It serves the five examples (wired to the scripted fake provider) and the scaled
 * checkout ({@link CheckoutSystem#demo}: saga with outbox, two routed providers, risk gate,
 * four ledger shards, hot merchant {@code m_hot} with sub-accounts), plus {@code /metrics}.
 * A background thread rolls the hot merchant's sub-accounts up every second and sweeps
 * payments left halfway every five seconds. One JSON log line per request goes to stdout.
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
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18021;
        Clock clock = Clock.systemUTC();
        FakePaymentProvider provider = new FakePaymentProvider(clock, new WebhookSigner(DEMO_WEBHOOK_SECRET),
                Sleeper.THREAD, Duration.ofMillis(500));
        PaymentService service = new PaymentService(clock, provider, Sleeper.THREAD, RetryPolicy.DEFAULT,
                FeeSchedule.DEFAULT,
                new WebhookVerifier(List.of(DEMO_WEBHOOK_SECRET), clock, WebhookVerifier.DEFAULT_TOLERANCE));
        CheckoutSystem checkout = CheckoutSystem.demo(clock);
        PaymentHttpServer server = new PaymentHttpServer(port, service, provider, clock, checkout, new Metrics(),
                System.out::println);
        ScheduledExecutorService background = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rollup-and-sweep");
            t.setDaemon(true);
            return t;
        });
        background.scheduleAtFixedRate(guarded("roll-up", checkout::rollUpHotAccounts, System.out::println), 1, 1,
                TimeUnit.SECONDS);
        background.scheduleAtFixedRate(guarded("sweep", checkout::sweep, System.out::println), 5, 5,
                TimeUnit.SECONDS);
        server.start();
        System.out.println("payment system listening on http://127.0.0.1:" + server.port());
    }

    /**
     * Wraps a periodic job so that a failure is logged and the next run still happens: a
     * {@link ScheduledExecutorService} silently cancels a job for good at its first exception.
     *
     * @param name name of the job in the log line
     * @param job  the job
     * @param log  receives one JSON line per failed run
     * @return the job, which never throws
     */
    public static Runnable guarded(String name, Runnable job, Consumer<String> log) {
        return () -> {
            try {
                job.run();
            } catch (RuntimeException | Error e) { // an Error cancels the job just as silently
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("ts", Instant.now().toString());
                line.put("level", "ERROR");
                line.put("msg", "background job failed, it runs again next time");
                line.put("job", name);
                line.put("error", e.toString());
                log.accept(Json.write(line));
            }
        };
    }
}
