package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.db.SchemaOwnershipException;
import com.tutorials.architectures.examples.Examples;
import com.tutorials.architectures.examples.Worlds;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.OrdersApi;
import com.tutorials.architectures.modules.orders.Prepared;
import com.tutorials.architectures.modules.orders.ProcessCrash;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.SagaRun;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.monolith.MonolithApp;
import com.tutorials.architectures.monolith.StranglerPayments;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.shared.DependencyException.Kind;
import com.tutorials.architectures.sim.SimResult;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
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
    void bugLocalTransactionOverRemoteServicesSellsStockForACancelledOrder() {
        @SuppressWarnings("unchecked")
        Map<String, Object> d = (Map<String, Object>) ((Map<String, Object>) Examples.consistency())
                .get("d_local_transaction_over_remote_services");
        assertEquals("CANCELLED", d.get("order"));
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

    /** Runs {@code once} the first time {@code method} is called, before or after the real call. */
    private static <T> T hook(Class<T> type, T target, String method, boolean before, Runnable once) {
        boolean[] done = {false};
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, args) -> {
            boolean now = m.getName().equals(method) && !done[0];
            done[0] |= now;
            if (now && before) {
                once.run();
            }
            try {
                Object result = m.invoke(target, args);
                if (now && !before) {
                    once.run();
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private static SagaOrders secondOrders(Worlds.Micro s, CartApi cart, InventoryApi inventory, PaymentsApi payments) {
        return Orders.saga(new Database("orders-db-2").claimSchema(Orders.MODULE, Orders.MODULE), s.catalog, cart,
                inventory, payments, SagaOptions.defaults(), s.clock);
    }

    @Test
    void bugAClientChosenIdCouldTakeTheServersNextOrderNumber() {
        // The server numbered its orders ord-000001, ord-000002, ... and "000001" is a valid
        // checkout id: the next customer without an id got a CONFIRMED order nobody had paid.
        Worlds.Monolith m = Worlds.monolith(3, 10);
        Worlds.Micro s = Worlds.micro(3, 10);
        for (OrdersApi orders : List.of(m.orders, s.orders())) {
            CartApi cart = orders == m.orders ? m.cart : s.cartService;
            cart.add("mallory", "sku-001", 1);
            cart.add("victim", "sku-003", 3);
            CheckoutResult first = orders.checkout("mallory", "000001");
            CheckoutResult second = orders.checkout("victim", null);
            assertEquals(CheckoutOutcome.CONFIRMED, second.outcome(), orders.style());
            assertNotEquals(first.orderId(), second.orderId(), "fix: two prefixes, two name spaces");
            assertEquals(2100, second.amountCents());
            assertEquals("mallory", orders.order(first.orderId()).orElseThrow().userId());
        }
        assertEquals(2, m.psp.approvedCharges());
        assertEquals(7, m.inventory.available("sku-003"));
        assertEquals(7, s.inventoryService.available("sku-003"));
    }

    @Test
    void bugTheCheckoutIdOfAnotherCustomerReturnedTheirOrder() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        Worlds.Micro s = Worlds.micro(3, 10);
        for (OrdersApi orders : List.of(m.orders, s.orders())) {
            CartApi cart = orders == m.orders ? m.cart : s.cartService;
            cart.add("ann", "sku-001", 1);
            cart.add("ben", "sku-002", 5);
            orders.checkout("ann", "same");
            assertThrows(IllegalStateException.class, () -> orders.checkout("ben", "same"),
                    "fix: 409, not a 201 CONFIRMED with ann's order");
            assertEquals(5, cart.cart("ben").lines().get(0).qty());
        }
    }

    @Test
    void bugTwoParallelCheckoutsOfOneCartBothSoldIt() {
        // A double click without a checkout id. Monolith: both read the cart before either paid.
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("ann", "sku-001", 1);
        Prepared a = m.orders.prepare("ann", null);
        Prepared b = m.orders.prepare("ann", null);
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.commit(a, m.orders.pay(a)).outcome());
        CheckoutResult second = m.orders.commit(b, m.orders.pay(b));
        assertEquals("CART_CHANGED", second.outcome().name(), "fix: the transaction reads the cart again");
        assertEquals(1, m.psp.moneyKept(), "the second payment was refunded");
        assertEquals(9, m.inventory.available("sku-001"));
        // Saga: the second one arrives while the first one is running, and is refused before it charges.
        Worlds.Micro s = Worlds.micro(3, 10);
        s.cartService.add("ann", "sku-001", 1);
        SagaRun first = s.orders().reserve(s.orders().start("ann", null));
        assertEquals("CART_CHANGED", s.orders().checkout("ann", null).outcome().name());
        assertEquals(CheckoutOutcome.CONFIRMED, s.orders().complete(s.orders().charge(first)).outcome());
        assertEquals(1, s.psp.approvedCharges());
        assertEquals(9, s.inventoryService.available("sku-001"));
        // It may also read the cart just before the first one clears it, and write its order after.
        Worlds.Micro t = Worlds.micro(3, 10);
        t.cartService.add("ann", "sku-001", 1);
        SagaOrders[] saga = new SagaOrders[1];
        saga[0] = secondOrders(t, hook(CartApi.class, t.cart, "cart", false,
                () -> assertEquals(CheckoutOutcome.CONFIRMED, saga[0].checkout("ann", null).outcome())),
                t.inventory, t.payments);
        assertEquals("CART_CHANGED", saga[0].checkout("ann", null).outcome().name());
        assertEquals(1, t.psp.approvedCharges());
        assertEquals(9, t.inventoryService.available("sku-001"));
    }

    @Test
    void bugWhatWasAddedToTheCartDuringThePaymentWasDeleted() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("ann", "sku-001", 1);
        Prepared p = m.orders.prepare("ann", "c1");
        m.cart.add("ann", "sku-001", 1);
        m.cart.add("ann", "sku-002", 5);
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.commit(p, m.orders.pay(p)).outcome());
        assertEquals(List.of(new CartLine("sku-001", 1), new CartLine("sku-002", 5)), m.cart.cart("ann").lines(),
                "fix: only the bought units leave the cart");
        // The saga after a crash: recovery runs seconds later, more than enough time to fill a cart.
        Worlds.Micro s = Worlds.micro(3, 10, new SagaOptions(true, SagaStep.CHARGED));
        s.cartService.add("ann", "sku-001", 1);
        assertThrows(ProcessCrash.class, () -> s.orders().checkout("ann", "c1"));
        s.cartService.add("ann", "sku-002", 5);
        assertEquals(1, s.restartOrders(SagaOptions.defaults()).recover());
        assertEquals(List.of(new CartLine("sku-002", 5)), s.cartService.cart("ann").lines());
    }

    @Test
    void bugAFailedCartClearLeftTheBoughtGoodsToBeBoughtAgain() {
        Worlds.Micro s = Worlds.micro(3, 10);
        s.cartService.add("ann", "sku-001", 1);
        SagaRun run = s.orders().charge(s.orders().reserve(s.orders().start("ann", "c1")));
        s.links.fail("cart", Kind.UNAVAILABLE);
        assertEquals(CheckoutOutcome.CONFIRMED, s.orders().complete(run).outcome());
        s.links.healAll();
        assertNotEquals(CheckoutOutcome.CONFIRMED, s.orders().checkout("ann", "c2").outcome(),
                "the cart still shows the bought goods, but it is not for sale");
        assertEquals(1, s.orders().recover(), "fix: the saga is not DONE before the cart is cleared");
        assertTrue(s.cartService.cart("ann").isEmpty());
        assertEquals(1, s.psp.approvedCharges());
    }

    @Test
    void bugAClearThatWasRetriedWouldTakeTheUnitsTwice() {
        Worlds.Micro s = Worlds.micro(3, 10);
        s.cartService.add("ann", "sku-001", 5);
        List<CartLine> bought = List.of(new CartLine("sku-001", 2));
        assertTrue(s.cartService.clear("ord-1", "ann", bought));
        assertTrue(s.cartService.clear("ord-1", "ann", bought), "the first answer was lost, the client retries");
        assertEquals(3, s.cartService.cart("ann").lines().get(0).qty(), "fix: the order id is the idempotency key");
        assertFalse(s.cartService.clear("ord-2", "ann", List.of(new CartLine("sku-001", 4))), "all or nothing");
        assertEquals(3, s.cartService.cart("ann").lines().get(0).qty());
    }

    @Test
    void bugTheMonolithKeptTheMoneyOfACheckoutThatNeverFinished() {
        // (1) the process dies between the payment and the transaction
        Worlds.Monolith m = Worlds.monolith(3, 1);
        m.cart.add("ann", "sku-001", 1);
        m.orders.pay(m.orders.prepare("ann", "crashed"));
        // (2) out of stock, and the provider is down when the refund is due
        m.cart.add("bob", "sku-002", 1);
        m.cart.add("cat", "sku-002", 1);
        Prepared cat = m.orders.prepare("cat", "short");
        PaymentResult paid = m.orders.pay(cat);
        m.orders.checkout("bob", "bob");
        m.psp.setDown(true);
        CheckoutResult r = m.orders.commit(cat, paid);
        assertEquals(CheckoutOutcome.OUT_OF_STOCK, r.outcome());
        assertTrue(r.compensations().get(0).contains("left for reconciliation"), r.compensations().toString());
        assertEquals(3, m.psp.moneyKept());
        m.orders.reconcile();
        assertEquals(0, m.orders.reconcile(), "the provider is still down");
        m.psp.setDown(false);
        assertEquals(2, m.orders.reconcile(), "fix: payments are compared with the orders");
        assertEquals(1, m.psp.moneyKept(), "only bob's");
        assertEquals(OrderStatus.CONFIRMED, m.orders.order("ord-bob").orElseThrow().status());
        assertEquals(OrderStatus.CANCELLED, m.orders.order("ord-crashed").orElseThrow().status());
        assertEquals(CheckoutOutcome.FAILED, m.orders.checkout("ann", "crashed").outcome());
        assertEquals(0, m.orders.reconcile());
    }

    @Test
    void bugAFailedCheckoutRefundedThePaymentOfItsOwnRetry() {
        // The answer of the first payment call is lost, and the client's retry (same checkout id,
        // same payment) confirms the order before the first request gets to its refund.
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("ann", "sku-001", 1);
        Prepared first = m.orders.prepare("ann", "c1");
        m.orders.pay(first);
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.checkout("ann", "c1").outcome());
        CheckoutResult late = m.orders.paymentFailed(first, new DependencyException("psp", Kind.TIMEOUT, "lost"));
        assertEquals(CheckoutOutcome.CONFIRMED, late.outcome(), "fix: the stored order decides");
        assertEquals(1, m.psp.moneyKept(), "a confirmed order stays paid");
        // and the other way round: the first one gives up, so the retry must not sell
        m.cart.add("ben", "sku-001", 1);
        Prepared b1 = m.orders.prepare("ben", "c2");
        Prepared b2 = m.orders.prepare("ben", "c2");
        m.orders.pay(b1);
        PaymentResult paid = m.orders.pay(b2);
        m.orders.paymentFailed(b1, new DependencyException("psp", Kind.TIMEOUT, "lost"));
        assertEquals(CheckoutOutcome.FAILED, m.orders.commit(b2, paid).outcome());
        assertEquals(1, m.psp.moneyKept());
        assertEquals(9, m.inventory.available("sku-001"));
    }

    @Test
    void reconciliationLeavesARunningCheckoutAloneAndIsNeverHalfRight() {
        Worlds.Monolith m = Worlds.monolith(3, 5);
        m.cart.add("ann", "sku-001", 1);
        Prepared p = m.orders.prepare("ann", "c1");
        PaymentResult paid = m.orders.pay(p);
        assertEquals(0, m.orders.reconcile(), "seen once: probably still running");
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.commit(p, paid).outcome());
        assertEquals(0, m.orders.reconcile());
        assertEquals(1, m.psp.moneyKept());
        // A checkout so slow that two passes see it: refunded, so it must not sell the goods.
        Prepared slow = m.orders.prepare("ben", "c2");
        assertTrue(slow.lines().isEmpty());
        m.cart.add("ben", "sku-001", 1);
        slow = m.orders.prepare("ben", "c2");
        paid = m.orders.pay(slow);
        m.orders.reconcile();
        assertEquals(1, m.orders.reconcile());
        assertEquals(CheckoutOutcome.FAILED, m.orders.commit(slow, paid).outcome());
        assertEquals(1, m.psp.moneyKept());
        assertEquals(4, m.inventory.available("sku-001"));
        assertEquals(1, m.cart.cart("ben").lines().size(), "ben keeps the cart and can try again");
    }

    @Test
    void bugTheRepeatOfAFailedMonolithCheckoutSaidTheCardWasDeclined() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("ann", "sku-001", 1);
        m.psp.setDown(true);
        m.orders.checkout("ann", "c1");
        m.psp.setDown(false);
        m.payments.refundIfCharged("ord-c1");
        for (int repeat = 1; repeat <= 3; repeat++) {
            assertEquals(CheckoutOutcome.FAILED, m.orders.checkout("ann", "c1").outcome(), "repeat " + repeat);
        }
        m.cart.add("declined-dan", "sku-001", 1);
        m.orders.checkout("declined-dan", "d1");
        assertEquals(CheckoutOutcome.PAYMENT_DECLINED, m.orders.checkout("declined-dan", "d1").outcome());
    }

    @Test
    void bugARetryWithAChangedCartSoldItForTheOldAmount() {
        Worlds.Monolith m = Worlds.monolith(3, 10);
        m.cart.add("ann", "sku-001", 1);
        Prepared first = m.orders.prepare("ann", "c1");
        PaymentResult paid = m.orders.pay(first);
        m.cart.add("ann", "sku-003", 9); // and the impatient customer clicks again, same checkout id
        assertThrows(IllegalStateException.class, () -> m.orders.checkout("ann", "c1"),
                "fix: a payment id stands for one amount");
        assertEquals(CheckoutOutcome.CONFIRMED, m.orders.commit(first, paid).outcome());
        assertEquals(500, m.orders.order("ord-c1").orElseThrow().amountCents());
        assertEquals(10, m.inventory.available("sku-003"));
    }

    @Test
    void bugASagaThatRecoveryOvertookBlockedEveryLaterRecovery() {
        // The charge answers after recovery has given the saga up and refunded it. The saga went on,
        // failed for ever on a released reservation, and its exception ended every recovery pass.
        Worlds.Micro s = Worlds.micro(3, 10);
        SagaOrders[] saga = new SagaOrders[1];
        saga[0] = secondOrders(s, s.cart, s.inventory, hook(PaymentsApi.class, s.payments, "charge", false, () -> {
            s.clock.advance(6_000_000);
            assertEquals(1, saga[0].recoverOlderThan(5_000_000));
        }));
        s.cartService.add("ann", "sku-001", 1);
        assertEquals(CheckoutOutcome.FAILED, saga[0].checkout("ann", "c1").outcome());
        assertEquals(0, s.psp.moneyKept());
        assertEquals(10, s.inventoryService.available("sku-001"));
        assertEquals(OrderStatus.CANCELLED, saga[0].order("ord-c1").orElseThrow().status());
        assertEquals(0, saga[0].recover(), "nothing is left to do");
        // the same while the reservation is on its way
        SagaOrders[] other = new SagaOrders[1];
        other[0] = secondOrders(s, s.cart, hook(InventoryApi.class, s.inventory, "reserve", true, () -> {
            s.clock.advance(6_000_000);
            assertEquals(1, other[0].recoverOlderThan(5_000_000));
        }), s.payments);
        assertEquals(CheckoutOutcome.FAILED, other[0].checkout("ann", "c2").outcome());
        assertEquals(10, s.inventoryService.available("sku-001"));
        assertEquals(0, s.psp.moneyKept());
    }

    @Test
    void bugOneSagaThatCannotBeFinishedStoppedTheRecoveryOfTheOthers() {
        Worlds.Micro s = Worlds.micro(3, 10, new SagaOptions(true, SagaStep.RESERVED));
        for (String user : List.of("ann", "ben")) {
            s.cartService.add(user, "sku-001", 2);
            assertThrows(ProcessCrash.class, () -> s.orders().checkout(user, user));
        }
        s.inventoryService.commit("ord-ann"); // somebody sold ann's units by hand: they cannot be released
        SagaOrders restarted = s.restartOrders(SagaOptions.defaults());
        assertThrows(IllegalStateException.class, restarted::recover, "still reported");
        assertEquals(OrderStatus.CANCELLED, restarted.order("ord-ben").orElseThrow().status(), "fix: ben's is done");
        assertEquals(8, s.inventoryService.available("sku-001"));
        assertEquals(1, restarted.backlog().sagas());
    }

    @Test
    void bugTheStranglerAtZeroPercentDependedOnTheNewService() {
        PaymentsApi down = downService();
        StranglerPayments router = new StranglerPayments(down);
        MonolithApp app = new MonolithApp(3, 100, router::wrap);
        app.addToCart("ann", "sku-001", 1);
        assertEquals(CheckoutOutcome.CONFIRMED, app.checkout("ann", "c1").outcome(), "0%: nobody needs the service");
        router.setPercent(100);
        assertEquals(PaymentStatus.REFUNDED, router.refundIfCharged("ord-c1"), "an old payment does not need it either");
        // lowering the share must not send the retry of a moved payment to the other side
        FakePaymentProvider psp = new FakePaymentProvider();
        PaymentsApi extracted = Payments.create(new Database("payments-db").claimSchema(Payments.MODULE,
                Payments.MODULE), psp);
        StranglerPayments back = new StranglerPayments(extracted);
        MonolithApp old = new MonolithApp(3, 100, back::wrap);
        back.setPercent(100);
        back.charge("ord-moved", "ann", 500);
        back.setPercent(0);
        assertTrue(back.charge("ord-moved", "ann", 500).duplicate());
        assertEquals(1, psp.approvedCharges() + old.psp().approvedCharges(), "charged once");
        assertEquals(1, back.unsettled().size());
        assertEquals("ord-moved", back.payment("ord-moved").orElseThrow().id());
        app.close();
        old.close();
    }

    private static PaymentsApi downService() {
        return (PaymentsApi) Proxy.newProxyInstance(PaymentsApi.class.getClassLoader(),
                new Class<?>[] {PaymentsApi.class}, (p, m, args) -> {
                    throw new DependencyException("payments", Kind.UNAVAILABLE, "connection refused");
                });
    }
}
