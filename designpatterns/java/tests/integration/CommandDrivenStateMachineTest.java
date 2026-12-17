package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.command.Command;
import behavioral.command.CommandHistory;
import behavioral.state.InvalidTransitionException;
import behavioral.state.Order;
import behavioral.state.OrderStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Command objects drive the State-pattern order lifecycle; undo restores the
 * previous state.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CommandDrivenStateMachineTest {

    /** A command that fires one lifecycle event and remembers the status before it (a memento). */
    private static final class TransitionCommand implements Command {
        private final Order order;
        private final String event;
        private OrderStatus before;

        TransitionCommand(Order order, String event) {
            this.order = order;
            this.event = event;
        }

        @Override
        public void execute() {
            OrderStatus snapshot = order.status();
            order.handle(event); // throws for an invalid event: then nothing is recorded
            before = snapshot;
        }

        @Override
        public void undo() {
            order.restore(before);
        }
    }

    @Test
    void undoAndRedoWalkTheLifecycle() {
        Order order = new Order("o1");
        CommandHistory history = new CommandHistory();
        history.execute(new TransitionCommand(order, "pay"));
        history.execute(new TransitionCommand(order, "ship"));
        assertEquals(OrderStatus.SHIPPED, order.status());

        history.undo();
        assertEquals(OrderStatus.PAID, order.status());
        history.undo();
        assertEquals(OrderStatus.NEW, order.status());
        history.redo();
        assertEquals(OrderStatus.PAID, order.status());
    }

    @Test
    void invalidTransitionIsNotRecorded() {
        Order order = new Order("o1");
        CommandHistory history = new CommandHistory();
        assertThrows(InvalidTransitionException.class, () -> history.execute(new TransitionCommand(order, "ship")));
        assertFalse(history.canUndo());
        assertEquals(OrderStatus.NEW, order.status());
    }

    @Test
    void undoingACancellationReopensTheOrder() {
        Order order = new Order("o1");
        CommandHistory history = new CommandHistory();
        history.execute(new TransitionCommand(order, "pay"));
        history.execute(new TransitionCommand(order, "cancel"));
        assertThrows(InvalidTransitionException.class, order::ship);
        history.undo();
        assertEquals(OrderStatus.SHIPPED, order.ship()); // the state machine still enforces the rules
    }
}
