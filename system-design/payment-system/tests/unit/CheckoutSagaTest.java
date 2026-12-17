package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.checkout.NotificationService.Email;
import com.tutorials.payments.checkout.OrderStatus;
import com.tutorials.payments.checkout.PaymentParticipant;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.routing.SimulatedPsp.Scripted;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The checkout saga: order, risk, provider, ledger and notification services talking
 * through transactional outboxes, with compensations.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CheckoutSagaTest {

    private final CheckoutWorld w = new CheckoutWorld();

    private List<String> emails(String orderId) {
        return w.system.notifications().sentFor(orderId).stream().map(Email::template).toList();
    }

    private PaymentParticipant.Payment payment(String orderId) {
        return w.system.payments().paymentForOrder(orderId).orElseThrow();
    }

    @Test
    void theHappyPathConfirmsTheOrderBooksTheCaptureAndSendsOneEmail() {
        w.system.orders().setStock("sku-1", 10);
        assertEquals(OrderStatus.CONFIRMED, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa").status());
        assertEquals(List.of("order_confirmed"), emails("o-1"));
        assertEquals(9, w.system.orders().stock("sku-1"));
        assertEquals(1_912, w.ledger.balance(Accounts.merchantPayable("m_1", "USD")));
        assertEquals("psp_a", payment("o-1").psp());
        assertEquals(0, w.ledger.imbalance());
    }

    @Test
    void placingTheSameOrderTwiceChargesOnce() {
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(1, w.pspA.calls());
        assertEquals(List.of("order_confirmed"), emails("o-1"));
    }

    @Test
    void aDeclineCompensatesByReleasingTheStock() {
        w.system.orders().setStock("sku-1", 1);
        w.pspA.script(Scripted.DECLINE);
        assertEquals(OrderStatus.CANCELLED, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa").status());
        assertEquals(1, w.system.orders().stock("sku-1"), "stock released");
        assertEquals(List.of("payment_failed"), emails("o-1"));
        assertEquals(0, w.pspB.calls(), "a decline is an answer: never try another provider");
        assertEquals(0, w.ledger.balance(Accounts.merchantPayable("m_1", "USD")));
    }

    @Test
    void whenEveryProviderRefusesTheOrderFailsAndNothingIsBooked() {
        w.pspA.script(Scripted.UNAVAILABLE);
        w.pspB.script(Scripted.UNAVAILABLE);
        assertEquals(OrderStatus.CANCELLED, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa").status());
        assertEquals(PaymentParticipant.Status.FAILED, payment("o-1").status());
    }

    @Test
    void aRiskyPaymentWaitsForReviewThenIsChargedOnApproval() {
        assertEquals(OrderStatus.IN_REVIEW, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_risky").status());
        assertEquals(0, w.pspA.calls());
        w.system.approveReview("o-1");
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
        assertEquals(List.of("order_in_review", "order_confirmed"), emails("o-1"));
    }

    @Test
    void aFraudulentPaymentIsDeclinedBeforeAnyProviderIsCalled() {
        assertEquals(OrderStatus.CANCELLED, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_fraud").status());
        assertEquals(0, w.pspA.calls() + w.pspB.calls());
    }

    @Test
    void anUnknownOutcomeWaitsForTheSweeperWhichAsksThePinnedProvider() {
        w.pspA.script(Scripted.SLOW);
        w.pspA.scriptStatus(false, false, false);
        assertEquals(OrderStatus.PAYMENT_PENDING, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa").status());
        assertEquals(PaymentParticipant.Status.UNKNOWN, payment("o-1").status());
        assertEquals(List.of(), emails("o-1"), "no email while we do not know");
        assertEquals(1, w.system.sweep());
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
        assertEquals(0, w.pspB.calls());
    }

    @Test
    void aCaptureThatArrivesAfterTheOrderExpiredIsRefunded() {
        w.system.orders().setStock("sku-1", 5);
        w.pspA.script(Scripted.SLOW);
        w.pspA.scriptStatus(false, false, false);
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(1, w.system.expire(Duration.ofSeconds(5)));
        assertEquals(5, w.system.orders().stock("sku-1"));
        w.system.sweep();
        assertEquals(OrderStatus.CANCELLED_REFUNDED, w.system.orders().order("o-1").status());
        assertEquals(PaymentParticipant.Status.REFUNDED, payment("o-1").status());
        assertEquals(List.of("order_expired", "payment_refunded"), emails("o-1"));
        assertEquals(0, w.ledger.imbalance());
    }

    @Test
    void relayCrashesDuplicatesAndReorderingStillGiveExactlyOneEmailPerOrder() {
        w.system.relay().crashAfterPublish(m -> true);
        w.system.bus().duplicateEvery(2).reorder(7);
        for (int i = 0; i < 40; i++) {
            w.system.checkout("o-" + i, "m_" + (i % 5), 1_000 + i, "USD", "tok_visa");
        }
        assertTrue(w.system.relay().republished() > 0);
        assertTrue(w.system.databases().stream().mapToLong(d -> d.duplicatesSkipped()).sum() > 0);
        for (int i = 0; i < 40; i++) {
            assertEquals(List.of("order_confirmed"), emails("o-" + i), "o-" + i);
        }
        assertEquals(40, w.pspA.successfulCharges());
        assertEquals(0, w.system.bus().deadLetters().size());
    }
}
