package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.IllegalPaymentTransitionException;
import com.tutorials.payments.payment.Payment;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.PaymentStateMachine;
import com.tutorials.payments.payment.PaymentStatus;
import com.tutorials.payments.payment.RetryPolicy;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 3: the payment state machine, retry policy and fees.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PaymentModelTest {

    private static final Instant T = Instant.parse("2026-05-01T09:00:00Z");

    @Test
    void theTableAllowsOnlyTheDocumentedTransitions() {
        assertEquals(EnumSet.of(PaymentStatus.SUCCEEDED, PaymentStatus.FAILED, PaymentStatus.UNKNOWN),
                PaymentStateMachine.next(PaymentStatus.PROCESSING));
        assertTrue(PaymentStateMachine.canMove(PaymentStatus.UNKNOWN, PaymentStatus.SUCCEEDED));
        // FAILED is final: a payment we told the client failed must never quietly succeed.
        assertTrue(PaymentStateMachine.next(PaymentStatus.FAILED).isEmpty());
        assertFalse(PaymentStateMachine.canMove(PaymentStatus.CREATED, PaymentStatus.SUCCEEDED));
        assertFalse(PaymentStateMachine.canMove(PaymentStatus.UNKNOWN, PaymentStatus.PROCESSING));
    }

    @Test
    void aMerchantIdCannotRunIntoAnotherMerchantsKeys() {
        // Keys are stored as <merchant>/payments/<key>: with a slash in the merchant id, merchant
        // "a/payments/x" with key "k" and merchant "a" with key "x/payments/k" would share one entry.
        for (String bad : List.of("a/payments/x", "a b", "m".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> new PaymentRequest(bad, 2000, "USD", "tok"), bad);
        }
        assertEquals("m_coffee.eu-1", new PaymentRequest("m_coffee.eu-1", 2000, "USD", "tok").merchantId());
    }

    @Test
    void anIllegalMoveThrowsAndKeepsTheHistory() {
        Payment p = new Payment("pay_1", new PaymentRequest("m1", 2000, "USD", "tok"), T);
        p.moveTo(PaymentStatus.PROCESSING, T, "sent");
        IllegalPaymentTransitionException e = assertThrows(IllegalPaymentTransitionException.class,
                () -> p.moveTo(PaymentStatus.REFUNDED, T, "no"));
        assertEquals(PaymentStatus.PROCESSING, e.from());
        assertEquals(2, p.history().size());
    }

    @Test
    void backOffDoublesUpToTheCap() {
        RetryPolicy r = RetryPolicy.DEFAULT;
        assertEquals(Duration.ofMillis(200), r.backoff(1));
        assertEquals(Duration.ofMillis(400), r.backoff(2));
        assertEquals(Duration.ofMillis(800), r.backoff(3));
        assertEquals(Duration.ofSeconds(2), r.backoff(10));
        assertEquals(Duration.ofSeconds(2), r.backoff(1_000)); // no overflow on a huge attempt number
    }

    @Test
    void feesRoundHalfUpInMinorUnits() {
        FeeSchedule f = FeeSchedule.DEFAULT; // 2.9% + 30
        assertEquals(88, f.feeFor(2000)); // 58 + 30
        assertEquals(320, f.feeFor(10_000)); // 290 + 30
        assertEquals(31, f.feeFor(50)); // 1.45 rounds to 1
        assertEquals(31, f.feeFor(18)); // 0.522 rounds to 1
        assertEquals(30, f.feeFor(17)); // 0.493 rounds to 0
    }

    @Test
    void requestsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new PaymentRequest("m1", 49, "USD", "tok"));
        assertThrows(IllegalArgumentException.class, () -> new PaymentRequest("m1", 100_000_001, "USD", "tok"));
        assertThrows(IllegalArgumentException.class, () -> new PaymentRequest("m1", 2000, "usd", "tok"));
        assertThrows(IllegalArgumentException.class, () -> new PaymentRequest(" ", 2000, "USD", "tok"));
        assertThrows(IllegalArgumentException.class, () -> new PaymentRequest("m1", 2000, "USD", ""));
    }
}
