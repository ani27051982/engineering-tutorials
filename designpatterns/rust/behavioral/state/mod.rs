//! # State
//!
//! An order moves through `NEW → PAID → SHIPPED → DELIVERED`, and can be
//! cancelled from `NEW` or `PAID`. Instead of one big `match (state, event)`,
//! each state is its own type implementing [`OrderState`], and each type only
//! overrides the transitions that are legal *from that state*. Every other
//! transition falls through to the trait's default method, which returns an
//! error.
//!
//! ```text
//!   NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
//!    |            |
//!    +--cancel----+--cancel--> CANCELLED
//! ```
//!
//! Adding a state means adding one type; existing states do not change.
//! Rust note: for a closed set of states an `enum` + `match` is often simpler
//! and lets the compiler check exhaustiveness. The trait-object version is
//! shown here because it is the State pattern, and because it scales better
//! when each state carries a lot of behaviour.
//!
//! An invalid event returns [`TransitionError`] and leaves the order exactly
//! as it was (`designpatterns/fixtures/regression/state.json`).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The observable status of an order. Used for display, comparison and undo.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum OrderStatus {
    /// Created, not yet paid.
    New,
    /// Paid, waiting to ship.
    Paid,
    /// Handed to the carrier.
    Shipped,
    /// Received by the customer (terminal).
    Delivered,
    /// Cancelled before shipping (terminal).
    Cancelled,
}

impl OrderStatus {
    /// Upper-case name used in the fixtures, e.g. `"PAID"`.
    pub fn as_str(self) -> &'static str {
        match self {
            OrderStatus::New => "NEW",
            OrderStatus::Paid => "PAID",
            OrderStatus::Shipped => "SHIPPED",
            OrderStatus::Delivered => "DELIVERED",
            OrderStatus::Cancelled => "CANCELLED",
        }
    }

    /// The state object that implements this status.
    fn into_state(self) -> Box<dyn OrderState> {
        match self {
            OrderStatus::New => Box::new(New),
            OrderStatus::Paid => Box::new(Paid),
            OrderStatus::Shipped => Box::new(Shipped),
            OrderStatus::Delivered => Box::new(Delivered),
            OrderStatus::Cancelled => Box::new(Cancelled),
        }
    }
}

impl fmt::Display for OrderStatus {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// An event that is not allowed in the current state (or is not an event at all).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransitionError {
    /// The state the order was (and still is) in.
    pub from: OrderStatus,
    /// The rejected event name.
    pub event: String,
}

impl fmt::Display for TransitionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "cannot {} an order in state {}", self.event, self.from)
    }
}

impl std::error::Error for TransitionError {}

/// Behaviour of one state. Each method returns the next state, or an error.
///
/// The defaults reject the event, so a state only implements the
/// transitions it allows. That is where this pattern removes the big switch.
pub trait OrderState: fmt::Debug {
    /// Which status this state object represents.
    fn status(&self) -> OrderStatus;

    /// Handles a `pay` event.
    ///
    /// # Errors
    /// [`TransitionError`] unless overridden.
    fn pay(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Err(reject(self.status(), "pay"))
    }

    /// Handles a `ship` event.
    ///
    /// # Errors
    /// [`TransitionError`] unless overridden.
    fn ship(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Err(reject(self.status(), "ship"))
    }

    /// Handles a `deliver` event.
    ///
    /// # Errors
    /// [`TransitionError`] unless overridden.
    fn deliver(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Err(reject(self.status(), "deliver"))
    }

    /// Handles a `cancel` event.
    ///
    /// # Errors
    /// [`TransitionError`] unless overridden.
    fn cancel(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Err(reject(self.status(), "cancel"))
    }
}

fn reject(from: OrderStatus, event: &str) -> TransitionError {
    TransitionError {
        from,
        event: event.to_string(),
    }
}

/// State: created, not paid.
#[derive(Debug)]
struct New;
/// State: paid.
#[derive(Debug)]
struct Paid;
/// State: shipped.
#[derive(Debug)]
struct Shipped;
/// State: delivered (terminal, overrides nothing).
#[derive(Debug)]
struct Delivered;
/// State: cancelled (terminal, overrides nothing).
#[derive(Debug)]
struct Cancelled;

impl OrderState for New {
    fn status(&self) -> OrderStatus {
        OrderStatus::New
    }
    fn pay(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Ok(Box::new(Paid))
    }
    fn cancel(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Ok(Box::new(Cancelled))
    }
}

impl OrderState for Paid {
    fn status(&self) -> OrderStatus {
        OrderStatus::Paid
    }
    fn ship(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Ok(Box::new(Shipped))
    }
    fn cancel(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Ok(Box::new(Cancelled))
    }
}

impl OrderState for Shipped {
    fn status(&self) -> OrderStatus {
        OrderStatus::Shipped
    }
    fn deliver(&self) -> Result<Box<dyn OrderState>, TransitionError> {
        Ok(Box::new(Delivered))
    }
}

impl OrderState for Delivered {
    fn status(&self) -> OrderStatus {
        OrderStatus::Delivered
    }
}

impl OrderState for Cancelled {
    fn status(&self) -> OrderStatus {
        OrderStatus::Cancelled
    }
}

/// The context: an order that delegates every event to its current state.
///
/// ```
/// use designpatterns::behavioral::state::{Order, OrderStatus};
/// let mut order = Order::new();
/// assert_eq!(order.handle("pay").unwrap(), OrderStatus::Paid);
/// assert!(order.handle("deliver").is_err());   // must ship first
/// assert_eq!(order.status(), OrderStatus::Paid); // unchanged by the error
/// ```
#[derive(Debug)]
pub struct Order {
    state: Box<dyn OrderState>,
}

impl Default for Order {
    fn default() -> Self {
        Self::new()
    }
}

impl Order {
    /// A new order in state `NEW`.
    pub fn new() -> Self {
        Order {
            state: Box::new(New),
        }
    }

    /// The current status.
    pub fn status(&self) -> OrderStatus {
        self.state.status()
    }

    /// Applies a transition result: replace the state only on success, so
    /// an error leaves the order untouched.
    fn apply(
        &mut self,
        next: Result<Box<dyn OrderState>, TransitionError>,
    ) -> Result<OrderStatus, TransitionError> {
        self.state = next?;
        Ok(self.status())
    }

    /// `pay` event. Allowed from NEW.
    ///
    /// # Errors
    /// [`TransitionError`] from any other state.
    pub fn pay(&mut self) -> Result<OrderStatus, TransitionError> {
        let next = self.state.pay();
        self.apply(next)
    }

    /// `ship` event. Allowed from PAID.
    ///
    /// # Errors
    /// [`TransitionError`] from any other state.
    pub fn ship(&mut self) -> Result<OrderStatus, TransitionError> {
        let next = self.state.ship();
        self.apply(next)
    }

    /// `deliver` event. Allowed from SHIPPED.
    ///
    /// # Errors
    /// [`TransitionError`] from any other state.
    pub fn deliver(&mut self) -> Result<OrderStatus, TransitionError> {
        let next = self.state.deliver();
        self.apply(next)
    }

    /// `cancel` event. Allowed from NEW and PAID.
    ///
    /// # Errors
    /// [`TransitionError`] from any other state.
    pub fn cancel(&mut self) -> Result<OrderStatus, TransitionError> {
        let next = self.state.cancel();
        self.apply(next)
    }

    /// Dispatches an event by name (`"pay"`, `"ship"`, `"deliver"`, `"cancel"`).
    ///
    /// # Errors
    /// [`TransitionError`] for an illegal or unknown event; the state is unchanged.
    pub fn handle(&mut self, event: &str) -> Result<OrderStatus, TransitionError> {
        match event {
            "pay" => self.pay(),
            "ship" => self.ship(),
            "deliver" => self.deliver(),
            "cancel" => self.cancel(),
            other => Err(reject(self.status(), other)),
        }
    }

    /// **For undo only.** Puts the order back into a status captured earlier
    /// (a memento). It bypasses the transition rules on purpose: undoing
    /// `pay` has to go from PAID back to NEW, which no event allows.
    pub fn restore(&mut self, status: OrderStatus) {
        self.state = status.into_state();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn happy_path() {
        let mut o = Order::new();
        assert_eq!(o.status(), OrderStatus::New);
        assert_eq!(o.pay(), Ok(OrderStatus::Paid));
        assert_eq!(o.ship(), Ok(OrderStatus::Shipped));
        assert_eq!(o.deliver(), Ok(OrderStatus::Delivered));
    }

    #[test]
    fn cancel_from_new_and_paid_only() {
        let mut a = Order::new();
        assert_eq!(a.cancel(), Ok(OrderStatus::Cancelled));
        let mut b = Order::new();
        b.pay().unwrap();
        assert_eq!(b.cancel(), Ok(OrderStatus::Cancelled));
        let mut c = Order::new();
        c.pay().unwrap();
        c.ship().unwrap();
        assert!(c.cancel().is_err());
        assert_eq!(c.status(), OrderStatus::Shipped);
    }

    #[test]
    fn invalid_event_keeps_state_and_explains() {
        let mut o = Order::new();
        let err = o.ship().unwrap_err();
        assert_eq!(
            err,
            TransitionError {
                from: OrderStatus::New,
                event: "ship".into()
            }
        );
        assert_eq!(err.to_string(), "cannot ship an order in state NEW");
        assert_eq!(o.status(), OrderStatus::New);
    }

    #[test]
    fn terminal_states_reject_everything() {
        let mut o = Order::new();
        o.cancel().unwrap();
        for event in ["pay", "ship", "deliver", "cancel"] {
            assert!(o.handle(event).is_err(), "{event} after cancel");
        }
        assert_eq!(o.status(), OrderStatus::Cancelled);
    }

    #[test]
    fn unknown_event_name_is_an_error() {
        let mut o = Order::new();
        assert_eq!(o.handle("refund").unwrap_err().event, "refund");
        assert_eq!(o.status(), OrderStatus::New);
    }

    #[test]
    fn restore_returns_to_a_captured_status() {
        let mut o = Order::new();
        let before = o.status();
        o.pay().unwrap();
        o.restore(before);
        assert_eq!(o.status(), OrderStatus::New);
        assert_eq!(
            o.pay(),
            Ok(OrderStatus::Paid),
            "restored state behaves like the real one"
        );
        assert_eq!(OrderStatus::Delivered.to_string(), "DELIVERED");
    }
}
