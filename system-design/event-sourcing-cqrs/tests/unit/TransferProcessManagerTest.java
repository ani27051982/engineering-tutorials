package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.saga.TransferProcessManager;
import com.tutorials.eventsourcing.saga.TransferProcessManager.Status;
import com.tutorials.eventsourcing.subscription.CatchUpSubscription;
import com.tutorials.eventsourcing.subscription.CheckpointStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The transfer process manager: events across two aggregates, compensation, retries
 * with backoff and idempotent steps.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TransferProcessManagerTest {

    private final ManualClock clock = new ManualClock(Instant.EPOCH);
    private BankApplication app;
    private final Map<String, TransferProcessManager.Transfer> state = new HashMap<>();

    @BeforeEach
    void accounts() {
        app = BankApplication.create(new ManualClock(Instant.EPOCH), 2);
        app.commands().handle(new Command.OpenAccount("ada", "Ada"));
        app.commands().handle(new Command.Deposit("ada", 1_000));
        app.commands().handle(new Command.OpenAccount("bob", "Bob"));
    }

    private TransferProcessManager manager(Function<Command, CommandResult> commands) {
        return new TransferProcessManager(state, commands, clock, 3, Duration.ofMillis(100));
    }

    private CatchUpSubscription subscribe(TransferProcessManager pm) {
        return new CatchUpSubscription("transfers", app.store(), new CheckpointStore(), pm, 1, 3);
    }

    private long balance(String id) {
        return app.repository().load(id).balanceCents();
    }

    @Test
    void aTransferDebitsThenCreditsDrivenByEvents() {
        TransferProcessManager pm = manager(app.commands()::handle);
        CatchUpSubscription sub = subscribe(pm);
        assertEquals(Status.REQUESTED, pm.start("t1", "ada", "bob", 400).status());
        assertEquals(600, balance("ada"));
        assertEquals(0, balance("bob"), "in flight: in neither balance");
        sub.poll(100); // TransferDebited -> credit
        assertEquals(Status.DEBITED, pm.get("t1").status());
        sub.poll(100); // TransferCredited -> done
        assertEquals(Status.COMPLETED, pm.get("t1").status());
        assertEquals(400, balance("bob"));
        assertEquals(pm.get("t1"), pm.start("t1", "ada", "bob", 400), "starting again is a no-op");
    }

    @Test
    void aRejectedCreditIsCompensatedByARefund() {
        TransferProcessManager pm = manager(app.commands()::handle);
        CatchUpSubscription sub = subscribe(pm);
        pm.start("t2", "ada", "nobody", 300);
        sub.catchUp(100, 10);
        assertEquals(Status.COMPENSATED, pm.get("t2").status());
        assertTrue(pm.get("t2").reason().contains("NOT_FOUND"));
        assertEquals(1_000, balance("ada"));
        assertEquals(3, app.store().readStream("ada").stream()
                .filter(e -> e.event().type().startsWith("Transfer")).count() + 1, "debit and refund, history kept");
    }

    @Test
    void aRejectedDebitFailsWithNothingToUndo() {
        TransferProcessManager pm = manager(app.commands()::handle);
        assertEquals(Status.FAILED, pm.start("t3", "ada", "bob", 5_000).status());
        assertEquals(1_000, balance("ada"));
    }

    @Test
    void transientCreditFailuresAreRetriedWithBackoffThenCompensated() {
        int[] failuresLeft = {2};
        TransferProcessManager pm = manager(cmd -> {
            if (cmd instanceof Command.CreditForTransfer && failuresLeft[0]-- > 0) {
                throw new IllegalStateException("timeout");
            }
            return app.commands().handle(cmd);
        });
        CatchUpSubscription sub = subscribe(pm);
        pm.start("t4", "ada", "bob", 100);
        sub.poll(100);
        assertEquals(1, pm.get("t4").attempts());
        assertEquals(Instant.EPOCH.plusMillis(100), pm.get("t4").nextAttemptAt());
        pm.tick(); // too early: nothing happens
        assertEquals(1, pm.get("t4").attempts());
        clock.advance(Duration.ofMillis(100));
        pm.tick();
        assertEquals(Instant.EPOCH.plusMillis(300), pm.get("t4").nextAttemptAt(), "100 ms, then 200 ms");
        clock.advance(Duration.ofMillis(200));
        pm.tick();
        sub.poll(100);
        assertEquals(Status.COMPLETED, pm.get("t4").status());

        failuresLeft[0] = 99;
        pm.start("t5", "ada", "bob", 50);
        for (int i = 0; i < 5; i++) {
            sub.poll(100);
            clock.advance(Duration.ofSeconds(1));
            pm.tick();
        }
        assertEquals(Status.COMPENSATED, pm.get("t5").status());
        assertEquals("credit failed 3 times", pm.get("t5").reason());
        assertEquals(900, balance("ada"));
        assertEquals(100, balance("bob"));
    }

    @Test
    void everyStepIsIdempotentAtTheAccount() {
        BankAccount ada = app.repository().load("ada");
        app.repository().save(ada, ada.debitForTransfer("t9", "bob", 10));
        ada = app.repository().load("ada");
        assertTrue(ada.debitForTransfer("t9", "bob", 10).isEmpty(), "a repeated debit is a no-op");
        assertEquals(0, app.commands().handle(new Command.DebitForTransfer("ada", "t9", "bob", 10)).events().size());
        app.commands().handle(new Command.CreditForTransfer("bob", "t9", "ada", 10));
        app.commands().handle(new Command.CreditForTransfer("bob", "t9", "ada", 10));
        assertEquals(1, app.store().readStream("bob").stream()
                .filter(e -> e.event() instanceof TransferCredited).count());
        assertThrows(DomainException.class,
                () -> app.commands().handle(new Command.RefundTransfer("bob", "never-debited", 5)));
        assertThrows(DomainException.class,
                () -> app.commands().handle(new Command.DebitForTransfer("ada", "self", "ada", 5)));
    }

    @Test
    void aRedeliveredDebitAfterLostStateDoesNotPayTwice() {
        TransferProcessManager pm = manager(app.commands()::handle);
        CatchUpSubscription sub = subscribe(pm);
        pm.start("t6", "ada", "bob", 200);
        sub.poll(1); // TransferDebited -> credit sent and state saved
        // The manager's state write is lost (crash before save): it believes REQUESTED again.
        state.put("t6", new TransferProcessManager.Transfer("t6", "ada", "bob", 200, Status.REQUESTED, 0, null, null));
        app.store().readAll(0).forEach(pm); // full redelivery
        sub.catchUp(100, 10);
        assertEquals(Status.COMPLETED, pm.get("t6").status());
        assertEquals(200, balance("bob"));
    }

    @Test
    void aCancelledTransferToAnUnknownAccountStaysOutWhenTheAccountIsOpenedLater() {
        TransferProcessManager pm = manager(app.commands()::handle);
        pm.start("t7", "ada", "carl", 300);
        subscribe(pm).catchUp(100, 10);
        assertEquals(Status.COMPENSATED, pm.get("t7").status());
        assertEquals(2, app.commands().handle(new Command.OpenAccount("carl", "Carl")).newVersion());
        assertThrows(DomainException.class, () -> app.commands().handle(new Command.OpenAccount("carl", "Eve")));
        // The credit was still on its way and arrives now, after the refund.
        assertThrows(DomainException.class,
                () -> app.commands().handle(new Command.CreditForTransfer("carl", "t7", "ada", 300)));
        assertEquals(1_000, balance("ada") + balance("carl"));
        assertEquals(0, app.projection().find("carl").orElseThrow().transactionCount());
    }

    @Test
    void theStateIsRebuiltFromTheEventLogWithoutMovingMoney() {
        TransferProcessManager pm = manager(app.commands()::handle);
        CatchUpSubscription sub = subscribe(pm);
        pm.start("done", "ada", "bob", 100);
        pm.start("undone", "ada", "nobody", 200);
        sub.catchUp(100, 10);
        pm.start("open", "ada", "bob", 50); // debited, its event not seen yet
        Map<String, TransferProcessManager.Transfer> before = new HashMap<>(state);

        state.clear(); // the table is lost: a new manager, an empty map, checkpoint 0
        long head = app.store().headPosition();
        TransferProcessManager rebuilt = manager(app.commands()::handle);
        subscribe(rebuilt).catchUp(100, 10);
        assertEquals(before.get("done"), rebuilt.get("done"));
        assertEquals(before.get("undone"), rebuilt.get("undone"), "with its reason");
        assertEquals(Status.COMPLETED, rebuilt.get("open").status(), "and the open transfer goes on");
        assertEquals(head + 1, app.store().headPosition(), "one new event: the credit of the open transfer");
        assertEquals(1_000, balance("ada") + balance("bob"));
    }

    @Test
    void aDebitThatArrivesAfterItWasRefusedIsGivenBack() {
        TransferProcessManager pm = manager(app.commands()::handle);
        CatchUpSubscription sub = subscribe(pm);
        assertEquals(Status.FAILED, pm.start("t8", "ada", "bob", 1_500).status());
        app.commands().handle(new Command.Deposit("ada", 1_000));
        app.commands().handle(new Command.DebitForTransfer("ada", "t8", "bob", 1_500)); // an old, slow message
        sub.catchUp(100, 10);
        assertEquals(Status.COMPENSATED, pm.get("t8").status());
        assertEquals(2_000, balance("ada"));
        assertEquals(0, balance("bob"));
    }

    @Test
    void cancellationAndRefundAreRetriedUntilTheyGetAnAnswer() {
        int[] failuresLeft = {4};
        TransferProcessManager pm = manager(cmd -> {
            if (!(cmd instanceof Command.DebitForTransfer) && failuresLeft[0] > 0) {
                failuresLeft[0]--;
                throw new IllegalStateException("timeout");
            }
            return app.commands().handle(cmd);
        });
        CatchUpSubscription sub = subscribe(pm);
        pm.start("t10", "ada", "bob", 400);
        sub.poll(100); // credit attempt 1
        for (int i = 0; i < 2; i++) { // credit attempts 2 and 3, then the cancellation: all without an answer
            clock.advance(Duration.ofSeconds(1));
            pm.tick();
        }
        assertEquals(Status.CANCELLING, pm.get("t10").status());
        assertEquals(600, balance("ada"), "no refund before the cancellation is certain");
        clock.advance(Duration.ofSeconds(1));
        pm.tick();
        failuresLeft[0] = 1;
        sub.poll(100); // cancellation seen, the refund gets no answer
        assertEquals(Status.COMPENSATING, pm.get("t10").status());
        clock.advance(Duration.ofSeconds(1));
        pm.tick();
        sub.poll(100);
        assertEquals(Status.COMPENSATED, pm.get("t10").status());
        assertEquals("credit failed 3 times", pm.get("t10").reason());
        assertEquals(1_000, balance("ada"));
    }

    @Test
    void aTransferIdCannotBeReusedForAnotherTransfer() {
        TransferProcessManager pm = manager(app.commands()::handle);
        pm.start("t1", "ada", "bob", 400);
        assertThrows(IllegalArgumentException.class, () -> pm.start("t1", "ada", "bob", 401));
        assertThrows(IllegalArgumentException.class, () -> pm.start("t1", "bob", "ada", 400));
    }
}
