package com.tutorials.payments.checkout;

import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.metrics.Metrics;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.risk.RiskGate;
import com.tutorials.payments.risk.SimulatedRiskService;
import com.tutorials.payments.routing.CircuitBreaker;
import com.tutorials.payments.routing.PspProfile;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedPsp;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The scaled checkout: order, payment and notification services, each with its own
 * database, outbox and inbox; an outbox relay and an at-least-once bus between them; the
 * risk gate, the provider router and the sharded ledger behind the payment step.
 *
 * <p>Calls are synchronous for the API and the tests: {@link #checkout} places the order
 * and then {@link #pump}s the relay and the bus until nothing is left to deliver. In
 * production each service runs its own consumers and the relay runs continuously; the
 * guarantees are the same because every step is idempotent.
 *
 * @author Animesh Kumar Dubey
 */
public final class CheckoutSystem {

    private final Clock clock;
    private final ShardedLedger ledger;
    private final PspRouter router;
    private final RiskGate risk;
    private final ServiceDatabase ordersDb = new ServiceDatabase("orders");
    private final ServiceDatabase paymentsDb = new ServiceDatabase("payments");
    private final ServiceDatabase notificationsDb = new ServiceDatabase("notifications");
    private final MessageBus bus = new MessageBus();
    private final OutboxRelay relay;
    private final OrderService orders;
    private final PaymentParticipant payments;
    private final NotificationService notifications;
    private final Set<String> hotMerchants = new TreeSet<>();

    /**
     * @param clock             injected clock
     * @param sleeper           spends provider latency and waits ({@code clock::advance} in tests)
     * @param ledger            the sharded ledger
     * @param router            the provider router
     * @param risk              the risk gate
     * @param fees              our fee
     * @param notificationInbox false turns the notification service's inbox off (the bug)
     */
    public CheckoutSystem(Clock clock, Sleeper sleeper, ShardedLedger ledger, PspRouter router, RiskGate risk,
                          FeeSchedule fees, boolean notificationInbox) {
        this.clock = clock;
        this.ledger = ledger;
        this.router = router;
        this.risk = risk;
        this.relay = new OutboxRelay(List.of(ordersDb, paymentsDb, notificationsDb), bus);
        this.orders = new OrderService(ordersDb, clock, bus);
        this.payments = new PaymentParticipant(paymentsDb, clock, sleeper, risk, router, ledger, fees, bus);
        this.notifications = new NotificationService(notificationsDb, bus, notificationInbox);
    }

    /**
     * The wiring {@code make run} serves: 4 ledger shards, two simulated providers
     * ({@code psp_a} 1.8% + 0.20, {@code psp_b} 2.2% + 0.20, both healthy with 2 ms median
     * latency that is not slept), a risk service with a 150 ms budget whose fallback approves up to
     * 50.00, and merchant {@code m_hot} split into 8 sub-accounts.
     *
     * @param clock the clock
     * @return the system
     */
    public static CheckoutSystem demo(Clock clock) {
        ShardedLedger ledger = new ShardedLedger(clock, 4);
        Duration timeout = Duration.ofSeconds(10);
        List<RoutedPsp> psps = List.of(
                new SimulatedPsp("psp_a", 180, 20, timeout, PspProfile.healthy(2), 11),
                new SimulatedPsp("psp_b", 220, 20, timeout, PspProfile.healthy(2), 12));
        PspRouter router = new PspRouter(psps, PspRouter.Settings.standard());
        RiskGate risk = new RiskGate(new SimulatedRiskService(Duration.ofMillis(20), 0.6, 13), Duration.ofMillis(150),
                5_000);
        CheckoutSystem s = new CheckoutSystem(clock, d -> { }, ledger, router, risk, FeeSchedule.DEFAULT, true);
        s.splitHotMerchant("m_hot", "USD", 8);
        return s;
    }

    /**
     * Gives a merchant sub-accounts so its captures spread over shards.
     *
     * @param merchantId  the merchant
     * @param currency    ISO code
     * @param subAccounts how many
     */
    public synchronized void splitHotMerchant(String merchantId, String currency, int subAccounts) {
        String account = ledger.merchantAccount(merchantId, currency);
        ledger.splitHotAccount(account, subAccounts);
        hotMerchants.add(account);
    }

    /**
     * Places an order and runs the saga as far as it goes.
     *
     * @param orderId    the client's order id (idempotent)
     * @param merchantId merchant
     * @param amountMinor amount
     * @param currency   ISO code
     * @param cardToken  card token
     * @return the order after the saga ran
     */
    public synchronized OrderService.Order checkout(String orderId, String merchantId, long amountMinor,
                                                    String currency, String cardToken) {
        OrderService.Order o = orders.place(orderId, merchantId, amountMinor, currency, cardToken, "sku-1");
        ledger.open(Accounts.merchantPayable(merchantId, currency), AccountType.LIABILITY, currency);
        pump();
        return o;
    }

    /**
     * Relays and delivers until quiet.
     *
     * @return deliveries made
     */
    public synchronized int pump() {
        int total = 0;
        while (true) {
            int published = relay.relayOnce();
            int delivered = bus.deliverAll();
            total += delivered;
            if (published == 0 && delivered == 0) {
                return total;
            }
        }
    }

    /**
     * Runs the sweeper over every payment left halfway (outcome unknown, abandoned while
     * charging, refund not confirmed), then the saga.
     *
     * @return payments settled
     */
    public synchronized int sweep() {
        int n = payments.resolveUnknown();
        pump();
        return n;
    }

    /**
     * Cancels orders waiting longer than {@code maxAge}, then runs the saga.
     *
     * @param maxAge longest wait
     * @return orders cancelled
     */
    public synchronized int expire(Duration maxAge) {
        int n = orders.expire(maxAge);
        pump();
        return n;
    }

    /**
     * Approves a payment held for review and runs the saga.
     *
     * @param orderId the order
     */
    public synchronized void approveReview(String orderId) {
        payments.approveReview(orderId);
        pump();
    }

    /**
     * Rolls every hot merchant's sub-accounts up into its main account (and completes a move
     * that an earlier crash left between its legs).
     *
     * @return minor units moved
     */
    public long rollUpHotAccounts() {
        long moved = 0;
        for (String a : List.copyOf(hotMerchants)) {
            moved += ledger.rollUp(a);
        }
        return moved;
    }

    /** @return the order service */
    public OrderService orders() {
        return orders;
    }

    /** @return the payment service */
    public PaymentParticipant payments() {
        return payments;
    }

    /** @return the notification service */
    public NotificationService notifications() {
        return notifications;
    }

    /** @return the bus (fault injection in tests) */
    public MessageBus bus() {
        return bus;
    }

    /** @return the relay (fault injection in tests) */
    public OutboxRelay relay() {
        return relay;
    }

    /** @return the ledger */
    public ShardedLedger ledger() {
        return ledger;
    }

    /** @return the router */
    public PspRouter router() {
        return router;
    }

    /** @return the risk gate */
    public RiskGate risk() {
        return risk;
    }

    /** @return the three service databases */
    public List<ServiceDatabase> databases() {
        return List.of(ordersDb, paymentsDb, notificationsDb);
    }

    /**
     * Registers gauges that read this system's state at scrape time.
     *
     * @param m the registry
     */
    public void registerMetrics(Metrics m) {
        m.gauge("checkout_orders", "Orders by status", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            orders.countByStatus().forEach((s, n) -> out.add(new Metrics.Sample(Map.of("status", s.name()), n)));
            return out;
        });
        m.gauge("checkout_payments", "Saga payments by status", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            payments.countByStatus().forEach((s, n) -> out.add(new Metrics.Sample(Map.of("status", s.name()), n)));
            return out;
        });
        m.gauge("checkout_notifications_sent", "Customer emails sent (the saga's user-visible effect)",
                () -> notifications.sent().size());
        m.gauge("outbox_backlog_messages", "Outbox rows not yet published (relay lag)", relay::backlog);
        m.gauge("outbox_published", "Outbox rows published, redeliveries included", relay::published);
        m.gauge("outbox_republished", "Outbox rows published more than once", relay::republished);
        m.gauge("inbox_duplicates_skipped", "Redelivered messages each service's inbox skipped", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (ServiceDatabase db : databases()) {
                out.add(new Metrics.Sample(Map.of("service", db.name()), db.duplicatesSkipped()));
            }
            return out;
        });
        m.gauge("bus_dead_letters", "Messages whose handler failed five times", () -> bus.deadLetters().size());
        m.gauge("risk_checks", "Risk checks made", risk::checks);
        m.gauge("risk_fallbacks", "Risk checks decided by the fallback rule (service late or down)",
                risk::fallbacks);
        m.gauge("psp_circuit_state", "Breaker per provider: 0 closed, 1 half-open, 2 open", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (RoutedPsp p : router.providers()) {
                CircuitBreaker b = router.breaker(p.name());
                out.add(new Metrics.Sample(Map.of("psp", p.name()), b.state().ordinal()));
            }
            return out;
        });
        m.gauge("psp_health", "Success EWMA per provider (1 = every recent call answered)", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (RoutedPsp p : router.providers()) {
                out.add(new Metrics.Sample(Map.of("psp", p.name()), Math.round(router.health(p.name()) * 1000) / 1000.0));
            }
            return out;
        });
        m.gauge("psp_calls", "Provider calls by outcome", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (RoutedPsp p : router.providers()) {
                long[] o = router.outcomes(p.name());
                Map<String, String> ok = new LinkedHashMap<>();
                ok.put("psp", p.name());
                ok.put("outcome", "answered");
                Map<String, String> bad = new LinkedHashMap<>();
                bad.put("psp", p.name());
                bad.put("outcome", "failed");
                out.add(new Metrics.Sample(ok, o[0]));
                out.add(new Metrics.Sample(bad, o[1]));
            }
            return out;
        });
        m.gauge("ledger_imbalance_minor", "Total debits minus total credits over every shard (must be 0)",
                ledger::imbalance);
        m.gauge("ledger_clearing_in_flight_minor", "Money between the two legs of cross-shard moves", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            ledger.clearingBalances().forEach((c, n) -> out.add(new Metrics.Sample(Map.of("currency", c), n)));
            return out;
        });
        m.gauge("ledger_shard_postings", "Ledger transactions per shard", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            int[] per = ledger.postingsPerShard();
            for (int i = 0; i < per.length; i++) {
                out.add(new Metrics.Sample(Map.of("shard", Integer.toString(i)), per[i]));
            }
            return out;
        });
    }
}
