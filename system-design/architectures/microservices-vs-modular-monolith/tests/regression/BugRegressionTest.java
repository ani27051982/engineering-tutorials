package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.db.SchemaOwnershipException;
import com.tutorials.architectures.examples.Examples;
import com.tutorials.architectures.examples.Worlds;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.ProcessCrash;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.SagaRun;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.shared.DependencyException.Kind;
import com.tutorials.architectures.sim.SimResult;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Every failure the lesson talks about, reproduced step by step, each next to its fix. The
 * test name says what goes wrong without the fix.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    @Test
    void bugRepeatedMonolithCheckoutAnsweredEmptyCartInsteadOfTheOrder() {
        // Found while writing this lesson: the monolith read the (already cleared) cart before
        // looking for the order of the same checkout id, so a client retry got 409 EMPTY_CART.
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("alice", "sku-001", 1);
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.checkout("alice", "retry-me").outcome());
        CheckoutResult again = m.orders.checkout("alice", "retry-me");
        assertEquals(CheckoutOutcome.CONFIRMED, again.outcome(), "fix: answer from the stored order first");
        assertEquals("ord-retry-me", again.orderId());
        assertEquals(1, m.psp.approvedCharges());
    }

    @Test
    void bugSagaCompensationStoppedAtTheFirstFailureAndKeptTheStockHeld() {
        // Found while writing this lesson: with payments down, the refund failed first and the
        // release never ran, so the stock stayed reserved until someone noticed.
        Worlds.Micro s = Worlds.micro(3, 5);
        s.cartService.add("alice", "sku-001", 2);
        s.links.fail("payments", Kind.UNAVAILABLE);
        CheckoutResult r = s.orders().checkout("alice", "c1");
        assertEquals(CheckoutOutcome.FAILED, r.outcome());
        assertEquals(5, s.inventoryService.available("sku-001"), "fix: every compensation is tried on its own");
        assertTrue(r.compensations().stream().anyMatch(c -> c.contains("left in the saga log for recovery")));
    }

    @Test
    void bugLocalTransactionOverRemoteServicesSellsStockForAnOrderThatDoesNotExist() {
        @SuppressWarnings("unchecked")
        Map<String, Object> d = (Map<String, Object>) ((Map<String, Object>) Examples.consistency())
                .get("d_local_transaction_over_remote_services");
        assertEquals(false, d.get("order stored"));
        assertEquals(8, d.get("sku-001 available (was 10, cart had 2)"), "2 units sold for nothing");
        // fix: the saga, where the cart clear is a best-effort last step after the commit point
        Worlds.Micro s = Worlds.micro(3, 10);
        s.cartService.add("alice", "sku-001", 2);
        SagaOrders saga = s.orders();
        SagaRun run = saga.charge(saga.reserve(saga.start("alice", "c1")));
        s.links.fail("cart", Kind.UNAVAILABLE);
        CheckoutResult r = saga.complete(run);
        assertEquals(CheckoutOutcome.CONFIRMED, r.outcome());
        assertEquals(8, s.inventoryService.available("sku-001"));
        assertEquals(OrderStatus.CONFIRMED, saga.order("ord-c1").orElseThrow().status(), "stock and order agree");
    }

    @Test
    void bugSagaWithoutADurableLogLeaksReservationsAfterACrash() {
        for (boolean durable : new boolean[] {false, true}) {
            Worlds.Micro s = Worlds.micro(3, 10, new SagaOptions(durable, SagaStep.RESERVED));
            s.cartService.add("alice", "sku-001", 2);
            assertThrows(ProcessCrash.class, () -> s.orders().checkout("alice", "c1"));
            SagaOrders restarted = s.restartOrders(new SagaOptions(durable, null));
            restarted.recover();
            assertEquals(durable ? 10 : 8, s.inventoryService.available("sku-001"),
                    durable ? "fix: the log says what to undo" : "nothing remembers the reservation");
        }
    }

    @Test
    void bugLateChargeAfterTheVoidWouldTakeMoneyForACancelledOrder() {
        Worlds.Micro s = Worlds.micro(3, 10);
        assertEquals(PaymentStatus.VOIDED, s.paymentsService.refundIfCharged("ord-late"),
                "the saga gave up and voided first");
        assertEquals(PaymentStatus.VOIDED, s.paymentsService.charge("ord-late", "alice", 500).status(),
                "fix: the tombstone refuses the charge that arrives later");
        assertEquals(0, s.psp.approvedCharges());
    }

    @Test
    void bugLateReserveAfterTheReleaseWouldHoldStockForever() {
        Worlds.Micro s = Worlds.micro(3, 10);
        assertFalse(s.inventoryService.release("ord-late"));
        assertEquals(ReserveResult.ALREADY_RELEASED, s.inventoryService.reserve("ord-late", Map.of("sku-001", 1)));
        assertEquals(10, s.inventoryService.available("sku-001"));
    }

    @Test
    void bugRetryWithANewIdempotencyKeyChargesTwice() {
        Worlds.Micro s = Worlds.micro(3, 10);
        s.paymentsService.charge("ord-7", "alice", 500);
        s.paymentsService.charge("ord-7", "alice", 500);
        assertEquals(1, s.psp.approvedCharges(), "fix: the key is the order id, the same on every retry");
        s.paymentsService.charge("ord-7-retry", "alice", 500);
        assertEquals(2, s.psp.approvedCharges(), "a key made up per attempt charges again");
    }

    @Test
    void bugLostUpdateWithoutReadValidationOversellsTheLastUnit() {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) ((Map<String, Object>) Examples.consistency())
                .get("b_lost_update");
        assertEquals(true, ((Map<?, ?>) b.get("database without read validation")).get("oversold"));
        assertEquals(false, ((Map<?, ?>) b.get("database with optimistic concurrency control")).get("oversold"));
    }

    @Test
    void bugAModuleReadingAnotherModulesTablesIsRefused() {
        Database db = new Database("shop-db");
        db.claimSchema("inventory", "inventory");
        assertThrows(SchemaOwnershipException.class, () -> db.claimSchema("inventory", "orders"));
    }

    @Test
    void bugSharedThreadPoolLetSlowPaymentsFailCatalogReads() {
        SimResult mono = GoldenScenarios.simulation().stream().filter(r -> r.architecture().equals("monolith")
                && r.scenario().startsWith("spike +")).findFirst().orElseThrow();
        SimResult fixed = GoldenScenarios.simulation().stream().filter(r -> r.architecture().equals(
                "monolith + bulkhead") && r.scenario().startsWith("spike +")).findFirst().orElseThrow();
        assertTrue(mono.readFailed() > 0);
        assertEquals(0, fixed.readFailed(), "fix: a bulkhead of 48 checkout permits per replica");
    }

    @Test
    void anomalyTheSagaShowsItsIntermediateStateAndTheMonolithDoesNot() {
        @SuppressWarnings("unchecked")
        Map<String, Object> a = (Map<String, Object>) ((Map<String, Object>) Examples.consistency())
                .get("a_intermediate_state");
        assertEquals("OUT_OF_STOCK", ((Map<?, ?>) a.get("microservices")).get("erin"),
                "a declined buyer's reservation turned erin away");
        assertEquals(1, ((Map<?, ?>) a.get("microservices")).get("available after dave's compensation"));
        assertEquals("CONFIRMED", ((Map<?, ?>) a.get("monolith")).get("erin"));
    }
}
