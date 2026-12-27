package regression;

import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.risk.RiskGate;
import com.tutorials.payments.risk.SimulatedRiskService;
import com.tutorials.payments.routing.PspProfile;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedPsp;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * A small checkout system for tests: two providers that always answer at once (until
 * scripted otherwise), a risk service that answers in 20 ms, a 4-shard ledger, and a clock
 * that only moves when the system sleeps.
 *
 * @author Animesh Kumar Dubey
 */
final class CheckoutWorld {

    final ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
    final ShardedLedger ledger = new ShardedLedger(clock, 4);
    final SimulatedPsp pspA = new SimulatedPsp("psp_a", 180, 20, Duration.ofSeconds(5), PspProfile.perfect(), 1);
    final SimulatedPsp pspB = new SimulatedPsp("psp_b", 220, 20, Duration.ofSeconds(5), PspProfile.perfect(), 2);
    final SimulatedRiskService riskService = new SimulatedRiskService(Duration.ofMillis(20), 0, 3);
    final PspRouter router;
    final RiskGate risk;
    final CheckoutSystem system;

    CheckoutWorld() {
        this(true, PspRouter.Policy.SAFE);
    }

    CheckoutWorld(boolean notificationInbox, PspRouter.Policy policy) {
        this(notificationInbox, policy, psp -> psp);
    }

    /** @param wrap lets a test put a faulty connection between the router and a provider */
    CheckoutWorld(boolean notificationInbox, PspRouter.Policy policy, UnaryOperator<RoutedPsp> wrap) {
        router = new PspRouter(List.of(wrap.apply(pspA), wrap.apply(pspB)), PspRouter.Settings.standard().withPolicy(policy));
        risk = new RiskGate(riskService, Duration.ofMillis(150), 5_000);
        system = new CheckoutSystem(clock, clock::advance, ledger, router, risk, FeeSchedule.DEFAULT,
                notificationInbox);
    }
}
