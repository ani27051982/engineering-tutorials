package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.examples.Worlds;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.ProcessCrash;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.shared.DependencyException.Kind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Checkout both ways: the monolith's local transaction and the microservices' saga, on the
 * same modules. Same answers on the happy path; different failure behaviour.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CheckoutTest {

    @Test
    void bothStylesConfirmTheSameOrderAndSellTheSameStock() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        Worlds.Micro s = Worlds.micro(3, 10);
        m.cart.add("alice", "sku-001", 2);
        s.cartService.add("alice", "sku-001", 2);
        long commits = m.db.commits();
        CheckoutResult a = m.orders.checkout("alice", "c1");
        CheckoutResult b = s.orders().checkout("alice", "c1");
        assertEquals(CheckoutOutcome.CONFIRMED, a.outcome());
        assertEquals(CheckoutOutcome.CONFIRMED, b.outcome());
        assertEquals(a.amountCents(), b.amountCents());
        assertEquals(8, m.inventory.available("sku-001"));
        assertEquals(8, s.inventoryService.available("sku-001"));
        assertTrue(m.cart.cart("alice").isEmpty());
        assertTrue(s.cartService.cart("alice").isEmpty());
        assertEquals(3, m.db.commits() - commits, "payment pending, payment approved, then ONE checkout commit");
        assertEquals(PaymentStatus.APPROVED, s.paymentsService.payment("ord-c1").orElseThrow().status());
    }

    @Test
    void aRepeatedCheckoutIsNotChargedTwice() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        Worlds.Micro s = Worlds.micro(3, 10);
        m.cart.add("alice", "sku-001", 1);
        s.cartService.add("alice", "sku-001", 1);
        m.orders.checkout("alice", "c1");
        s.orders().checkout("alice", "c1");
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.checkout("alice", "c1").outcome());
        assertEquals(CheckoutOutcome.CONFIRMED, s.orders().checkout("alice", "c1").outcome());
        assertEquals(1, m.psp.approvedCharges());
        assertEquals(1, s.psp.approvedCharges());
    }

    @Test
    void monolithOutOfStockRollsBackEverythingAndRefunds() {
        Worlds.Monolith m = Worlds.monolith(3, 1);
        m.cart.add("alice", "sku-001", 2);
        CheckoutResult r = m.orders.checkout("alice", "c1");
        assertEquals(CheckoutOutcome.OUT_OF_STOCK, r.outcome());
        assertEquals(1, m.inventory.available("sku-001"));
        assertEquals(0, m.psp.moneyKept());
        assertEquals(1, m.cart.cart("alice").lines().size(), "the cart was not cleared");
    }

    @Test
    void sagaDeclinedPaymentReleasesTheStock() {
        Worlds.Micro s = Worlds.micro(3, 5);
        s.cartService.add("declined-bob", "sku-001", 2);
        CheckoutResult r = s.orders().checkout("declined-bob", "c1");
        assertEquals(CheckoutOutcome.PAYMENT_DECLINED, r.outcome());
        assertTrue(r.compensations().contains("inventory: released"), r.compensations().toString());
        assertEquals(5, s.inventoryService.available("sku-001"));
        assertEquals(OrderStatus.CANCELLED, s.orders().order("ord-c1").orElseThrow().status());
    }

    @Test
    void sagaOutOfStockTakesNoMoney() {
        Worlds.Micro s = Worlds.micro(3, 1);
        s.cartService.add("alice", "sku-001", 2);
        CheckoutResult r = s.orders().checkout("alice", "c1");
        assertEquals(CheckoutOutcome.OUT_OF_STOCK, r.outcome());
        assertEquals(0, s.psp.chargeCalls(), "the saga reserves before it charges");
        assertEquals(OrderStatus.REJECTED, s.orders().order("ord-c1").orElseThrow().status());
    }

    @Test
    void sagaWithPaymentsDownCompensatesWhatItCanAndRecoveryFinishes() {
        Worlds.Micro s = Worlds.micro(3, 5);
        s.cartService.add("alice", "sku-001", 2);
        s.links.fail("payments", Kind.UNAVAILABLE);
        CheckoutResult r = s.orders().checkout("alice", "c1");
        assertEquals(CheckoutOutcome.FAILED, r.outcome());
        assertEquals(5, s.inventoryService.available("sku-001"), "the release did not wait for payments");
        s.links.healAll();
        s.clock.advance(10_000_000);
        assertEquals(1, s.orders().recoverOlderThan(5_000_000));
        assertEquals(PaymentStatus.VOIDED, s.paymentsService.payment("ord-c1").orElseThrow().status(),
                "recovery voided the payment, so a late charge is refused");
    }

    @Test
    void recoveryFinishesForwardOnceTheMoneyWasTaken() {
        Worlds.Micro s = Worlds.micro(3, 5, new SagaOptions(true, SagaStep.CHARGED));
        s.cartService.add("alice", "sku-001", 2);
        assertThrows(ProcessCrash.class, () -> s.orders().checkout("alice", "c1"));
        SagaOrders restarted = s.restartOrders(SagaOptions.defaults());
        assertEquals(1, restarted.recover());
        assertEquals(OrderStatus.CONFIRMED, restarted.order("ord-c1").orElseThrow().status());
        assertEquals(3, s.inventoryService.available("sku-001"));
        assertEquals(1, s.psp.approvedCharges());
    }

    @Test
    void recoveryCompensatesASagaThatCrashedWhileCharging() {
        Worlds.Micro s = Worlds.micro(3, 5, new SagaOptions(true, SagaStep.CHARGING));
        s.cartService.add("alice", "sku-001", 2);
        assertThrows(ProcessCrash.class, () -> s.orders().checkout("alice", "c1"));
        SagaOrders restarted = s.restartOrders(SagaOptions.defaults());
        assertEquals(1, restarted.recover());
        assertEquals(5, s.inventoryService.available("sku-001"));
        assertEquals(0, s.psp.moneyKept());
        assertEquals(OrderStatus.CANCELLED, restarted.order("ord-c1").orElseThrow().status());
    }

    @Test
    void recoverySkipsSagasThatAreStillYoung() {
        Worlds.Micro s = Worlds.micro(3, 5, new SagaOptions(true, SagaStep.RESERVED));
        s.cartService.add("alice", "sku-001", 1);
        assertThrows(ProcessCrash.class, () -> s.orders().checkout("alice", "c1"));
        SagaOrders restarted = s.restartOrders(SagaOptions.defaults());
        assertEquals(0, restarted.recoverOlderThan(5_000_000), "updated just now: probably still running");
        s.clock.advance(6_000_000);
        assertEquals(1, restarted.recoverOlderThan(5_000_000));
    }
}
