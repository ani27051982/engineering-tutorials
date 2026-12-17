//! Command objects driving the order state machine, with undo and redo.
//!
//! The generic `History<R>` from the command module is reused unchanged with
//! `R = Order`. Each command remembers the status before it ran (a memento)
//! so that undo can restore it, even though no *event* leads backwards.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::command::{Command, CommandError, History};
use designpatterns::behavioral::state::{Order, OrderStatus};

/// Sends one named event to an order.
struct OrderEventCommand {
    event: &'static str,
    previous: Option<OrderStatus>,
}

fn cmd(event: &'static str) -> Box<dyn Command<Order>> {
    Box::new(OrderEventCommand {
        event,
        previous: None,
    })
}

impl Command<Order> for OrderEventCommand {
    fn execute(&mut self, order: &mut Order) -> Result<(), CommandError> {
        let before = order.status();
        order
            .handle(self.event)
            .map_err(|e| CommandError(e.to_string()))?;
        // Only remember the memento once the transition really happened.
        self.previous = Some(before);
        Ok(())
    }

    fn undo(&mut self, order: &mut Order) {
        if let Some(status) = self.previous {
            order.restore(status);
        }
    }

    fn label(&self) -> String {
        self.event.to_string()
    }
}

#[test]
fn commands_move_the_order_forward() {
    let mut order = Order::new();
    let mut history = History::new();
    for event in ["pay", "ship", "deliver"] {
        history.execute(&mut order, cmd(event)).unwrap();
    }
    assert_eq!(order.status(), OrderStatus::Delivered);
}

#[test]
fn undo_and_redo_walk_the_lifecycle() {
    let mut order = Order::new();
    let mut history = History::new();
    history.execute(&mut order, cmd("pay")).unwrap();
    history.execute(&mut order, cmd("ship")).unwrap();

    assert!(history.undo(&mut order));
    assert_eq!(order.status(), OrderStatus::Paid);
    assert!(history.undo(&mut order));
    assert_eq!(order.status(), OrderStatus::New);
    assert!(!history.undo(&mut order), "empty history is a no-op");

    assert_eq!(history.redo(&mut order), Ok(true));
    assert_eq!(order.status(), OrderStatus::Paid);
    assert_eq!(history.redo(&mut order), Ok(true));
    assert_eq!(order.status(), OrderStatus::Shipped);
    assert_eq!(history.redo(&mut order), Ok(false));
}

#[test]
fn invalid_transition_is_rejected_and_not_recorded() {
    let mut order = Order::new();
    let mut history = History::new();
    let err = history.execute(&mut order, cmd("deliver")).unwrap_err();
    assert_eq!(
        err,
        CommandError("cannot deliver an order in state NEW".into())
    );
    assert_eq!(order.status(), OrderStatus::New);
    assert!(!history.can_undo());
}

#[test]
fn undo_after_cancel_reopens_the_order() {
    let mut order = Order::new();
    let mut history = History::new();
    history.execute(&mut order, cmd("pay")).unwrap();
    history.execute(&mut order, cmd("cancel")).unwrap();
    assert!(
        history.execute(&mut order, cmd("ship")).is_err(),
        "cancelled is terminal"
    );
    history.undo(&mut order);
    assert_eq!(order.status(), OrderStatus::Paid);
    // A new command after undo clears the redo stack (the cancel is gone).
    history.execute(&mut order, cmd("ship")).unwrap();
    assert!(!history.can_redo());
    assert_eq!(order.status(), OrderStatus::Shipped);
}
