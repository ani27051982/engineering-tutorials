package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import microservices.cqrs.CatalogProjector;
import microservices.cqrs.CatalogWriteModel;
import microservices.cqrs.CommandRejectedException;
import microservices.cqrs.ProductListView;
import microservices.databaseperservice.CreditLimitExceededException;
import microservices.databaseperservice.CustomerService;
import microservices.databaseperservice.OrderService;
import microservices.databaseperservice.SharedDatabase;
import microservices.databaseperservice.SharedDatabaseOrderService;
import microservices.deadletterqueue.DeadLetterQueue;
import microservices.deadletterqueue.Delivery;
import microservices.deadletterqueue.Outcome;
import microservices.deadletterqueue.RetryingConsumer;
import microservices.deadletterqueue.WorkQueue;
import microservices.eventsourcing.AccountEvent;
import microservices.eventsourcing.AccountService;
import microservices.eventsourcing.BankAccount;
import microservices.eventsourcing.ConcurrencyConflictException;
import microservices.eventsourcing.EventStore;
import microservices.eventsourcing.MoneyDeposited;
import microservices.eventsourcing.MoneyWithdrawn;
import microservices.idempotentconsumer.IdempotentMessageConsumer;
import microservices.idempotentconsumer.Message;
import microservices.idempotentconsumer.MessageHandler;
import microservices.idempotentconsumer.RecordFirstConsumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the microservices data patterns: each test name says
 * which bug it guards against.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MicroservicesDataBugRegressionTest {

    // -- databaseperservice ------------------------------------------------------------------

    /** Bug: an order service reading the customer table re-implements the credit rule wrongly. */
    @Test
    void sharedTableCreditCheckIgnoresExistingReservations() {
        SharedDatabase db = new SharedDatabase();
        db.customers().put("c1", new SharedDatabase.CustomerRow(10_000));
        SharedDatabaseOrderService shared = new SharedDatabaseOrderService(db);
        shared.placeOrder("o1", "c1", 6_000);
        shared.placeOrder("o2", "c1", 6_000);
        assertTrue(db.overCommitted("c1"));

        CustomerService customers = new CustomerService();
        customers.registerCustomer("c1", 10_000);
        OrderService orders = new OrderService(customers);
        orders.placeOrder("o1", "c1", 6_000);
        assertThrows(CreditLimitExceededException.class, () -> orders.placeOrder("o2", "c1", 6_000));
        assertEquals(4_000, customers.availableCredit("c1"));
    }

    /** Bug: storing the order before asking for credit leaves a PLACED order without credit. */
    @Test
    void rejectedCreditReservationMustNotLeaveAnOrderBehind() {
        CustomerService customers = new CustomerService();
        customers.registerCustomer("c1", 100);
        OrderService orders = new OrderService(customers);
        assertThrows(CreditLimitExceededException.class, () -> orders.placeOrder("o1", "c1", 101));
        assertTrue(orders.getOrder("o1").isEmpty());
    }

    /** Bug: a retried release giving the customer extra credit. */
    @Test
    void releasingCreditTwiceMustNotFreeItTwice() {
        CustomerService customers = new CustomerService();
        customers.registerCustomer("c1", 1_000);
        customers.reserveCredit("c1", "o1", 400);
        customers.reserveCredit("c1", "o2", 600);
        assertTrue(customers.releaseCredit("c1", "o1"));
        assertFalse(customers.releaseCredit("c1", "o1"));
        assertEquals(400, customers.availableCredit("c1"));
    }

    // -- cqrs --------------------------------------------------------------------------------

    /** Bug: a projector that replays from the start instead of from its checkpoint. */
    @Test
    void projectingTwiceMustNotApplyAnEventTwice() {
        CatalogWriteModel write = new CatalogWriteModel();
        ProductListView view = new ProductListView();
        CatalogProjector projector = new CatalogProjector(write, view);
        write.createProduct("p1", "Mug", "kitchen", 1200);
        write.adjustStock("p1", 1);
        assertEquals(2, projector.project());
        assertEquals(0, projector.project());
        assertEquals(2, view.checkpoint());
    }

    /** Bug: appending the event before validating, so the read side shows a refused change. */
    @Test
    void rejectedCommandMustNotRecordAnEvent() {
        CatalogWriteModel write = new CatalogWriteModel();
        write.createProduct("p1", "Mug", "kitchen", 1200);
        assertThrows(CommandRejectedException.class, () -> write.adjustStock("p1", -1));
        assertEquals(1, write.lastPosition());
    }

    // -- eventsourcing -----------------------------------------------------------------------

    /** Bug: appending without the expected version lets two withdrawals both pass the check. */
    @Test
    void staleWriterCannotOverdrawWithAnOutdatedBalance() {
        EventStore<AccountEvent> store = new EventStore<>();
        AccountService accounts = new AccountService(store);
        accounts.openAccount("a1", "ann");
        accounts.deposit("a1", 1_000);
        BankAccount first = accounts.load("a1");
        BankAccount second = accounts.load("a1");
        store.append("a1", first.version(), first.withdraw(1_000));
        ConcurrencyConflictException e = assertThrows(ConcurrencyConflictException.class,
                () -> store.append("a1", second.version(), second.withdraw(1_000)));
        assertEquals(2, e.expected());
        assertEquals(3, e.actual());
        assertEquals(0, accounts.balance("a1"));
    }

    /** Bug: writing events one by one and failing half-way through a batch. */
    @Test
    void conflictingAppendMustWriteNoneOfItsEvents() {
        EventStore<AccountEvent> store = new EventStore<>();
        store.append("s", 0, List.of(new MoneyDeposited(1)));
        assertThrows(ConcurrencyConflictException.class,
                () -> store.append("s", 0, List.of(new MoneyDeposited(2), new MoneyWithdrawn(1))));
        assertEquals(1, store.version("s"));
        assertEquals(1, store.readAll(0).size());
    }

    // -- idempotentconsumer ------------------------------------------------------------------

    private static MessageHandler flakyBilling() {
        AtomicInteger calls = new AtomicInteger();
        return (message, tx) -> {
            tx.put("acct", tx.get("acct") + Long.parseLong(message.body()));
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("database timeout");
            }
        };
    }

    /** Bug: id recorded first; the effect fails; the redelivery is skipped; the charge is lost. */
    @Test
    void recordingTheIdBeforeTheEffectLosesTheEffectWhenItFails() {
        RecordFirstConsumer buggy = new RecordFirstConsumer(flakyBilling());
        assertThrows(IllegalStateException.class, () -> buggy.handle(new Message("m1", "500")));
        assertFalse(buggy.handle(new Message("m1", "500")));
        assertEquals(0, buggy.value("acct"));

        IdempotentMessageConsumer fixed = new IdempotentMessageConsumer(flakyBilling(), () -> 0L, 60_000);
        assertThrows(IllegalStateException.class, () -> fixed.handle(new Message("m1", "500")));
        assertTrue(fixed.handle(new Message("m1", "500")));
        assertEquals(500, fixed.value("acct"));
    }

    /** Bug: applying writes as the handler makes them, so a failure leaves half an effect. */
    @Test
    void failedHandlerWritesMustNotLeakIntoState() {
        IdempotentMessageConsumer consumer = new IdempotentMessageConsumer((m, tx) -> {
            tx.put("a", 1);
            throw new IllegalStateException("second write failed");
        }, () -> 0L, 1_000);
        assertThrows(IllegalStateException.class, () -> consumer.handle(new Message("m1", "")));
        assertEquals(0, consumer.value("a"));
        assertEquals(0, consumer.remembered());
    }

    // -- deadletterqueue ---------------------------------------------------------------------

    /** Bug: retrying the head message in place, so one poison message stalls the queue. */
    @Test
    void poisonMessageMustNotBlockTheMessagesBehindIt() {
        WorkQueue queue = new WorkQueue();
        queue.publish("bad", "poison");
        queue.publish("good", "ok");
        RetryingConsumer consumer = new RetryingConsumer(queue, new DeadLetterQueue(), m -> {
            if (m.body().equals("poison")) {
                throw new IllegalArgumentException("unparseable");
            }
        }, 5);
        assertEquals(Outcome.RETRIED, consumer.processNext().orElseThrow().outcome());
        assertEquals(new Delivery("good", Outcome.ACKED, 1), consumer.processNext().orElseThrow());
    }

    /** Bug: redriving with the old attempt count, so the message dies again on its first try. */
    @Test
    void redriveMustResetTheAttemptCount() {
        WorkQueue queue = new WorkQueue();
        DeadLetterQueue dlq = new DeadLetterQueue();
        queue.publish("m1", "x");
        RetryingConsumer consumer = new RetryingConsumer(queue, dlq, m -> {
            throw new IllegalStateException("bug");
        }, 2);
        consumer.drain();
        assertEquals(1, dlq.size());
        dlq.redrive(queue);
        assertEquals(new Delivery("m1", Outcome.RETRIED, 1), consumer.processNext().orElseThrow());
    }
}
