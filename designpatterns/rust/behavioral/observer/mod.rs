//! # Observer
//!
//! An in-process publish/subscribe [`EventBus`]. Publishers call
//! [`EventBus::publish`] with a topic and a message; every subscriber of that
//! topic is notified **in subscription order**. Publishers and subscribers
//! never reference each other, only the bus.
//!
//! Rules (they match `designpatterns/fixtures/regression/observer.json`):
//!
//! * Subscribing the same subscriber to the same topic twice is ignored.
//! * Unsubscribing someone who is not subscribed is a no-op.
//! * Topics are isolated; publishing to a topic with no subscribers delivers nothing.
//! * Each delivery is recorded as `"subscriber:message"`.
//!
//! The bus is generic over the message type `M` (default `String`) so it can
//! carry structured events, such as the outbox events in the integration tests.
//!
//! A borrow-checker lesson: handlers are `FnMut` closures owned by the bus,
//! and [`EventBus::publish`] takes `&mut self`. A handler therefore cannot
//! publish back into the same bus while it runs. Re-entrant publishing is a
//! classic source of infinite loops in observer code; here a handler that
//! borrows the bus does not compile, and one that reaches it through an
//! `Rc<RefCell<EventBus>>` panics at run time ("already borrowed").
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// Callback run on delivery. Receives the topic and the message.
pub type Handler<M> = Box<dyn FnMut(&str, &M)>;

/// One subscriber on one topic.
struct Subscription<M> {
    subscriber: String,
    // `None` means "record the delivery only" (handy for tests and fixtures).
    handler: Option<Handler<M>>,
}

/// A synchronous, in-process event bus.
///
/// ```
/// use designpatterns::behavioral::observer::EventBus;
/// let mut bus: EventBus = EventBus::new();
/// bus.subscribe("billing", "order.created");
/// bus.subscribe("email", "order.created");
/// let delivered = bus.publish("order.created", &"o1".to_string());
/// assert_eq!(delivered, vec!["billing:o1", "email:o1"]);
/// ```
pub struct EventBus<M = String> {
    // Vec, not a set: the order of subscriptions is the order of delivery.
    topics: BTreeMap<String, Vec<Subscription<M>>>,
}

impl<M> fmt::Debug for EventBus<M> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let view: BTreeMap<&String, Vec<&String>> = self
            .topics
            .iter()
            .map(|(t, subs)| (t, subs.iter().map(|s| &s.subscriber).collect()))
            .collect();
        f.debug_struct("EventBus").field("topics", &view).finish()
    }
}

impl<M: fmt::Display> Default for EventBus<M> {
    fn default() -> Self {
        Self::new()
    }
}

impl<M: fmt::Display> EventBus<M> {
    /// An empty bus.
    pub fn new() -> Self {
        EventBus {
            topics: BTreeMap::new(),
        }
    }

    /// Subscribes `subscriber` to `topic` without a handler (deliveries are
    /// only reported by [`EventBus::publish`]). Returns `false` if it was
    /// already subscribed, in which case nothing changes.
    pub fn subscribe(&mut self, subscriber: &str, topic: &str) -> bool {
        self.add(subscriber, topic, None)
    }

    /// Subscribes `subscriber` to `topic` with a callback.
    /// Returns `false` (and drops `handler`) if it was already subscribed.
    pub fn subscribe_with(
        &mut self,
        subscriber: &str,
        topic: &str,
        handler: impl FnMut(&str, &M) + 'static,
    ) -> bool {
        self.add(subscriber, topic, Some(Box::new(handler)))
    }

    fn add(&mut self, subscriber: &str, topic: &str, handler: Option<Handler<M>>) -> bool {
        let subs = self.topics.entry(topic.to_string()).or_default();
        if subs.iter().any(|s| s.subscriber == subscriber) {
            return false;
        }
        subs.push(Subscription {
            subscriber: subscriber.to_string(),
            handler,
        });
        true
    }

    /// Removes `subscriber` from `topic`. Returns whether it was subscribed.
    pub fn unsubscribe(&mut self, subscriber: &str, topic: &str) -> bool {
        let Some(subs) = self.topics.get_mut(topic) else {
            return false;
        };
        let before = subs.len();
        // `retain` keeps the relative order of the others, so delivery order is stable.
        subs.retain(|s| s.subscriber != subscriber);
        subs.len() != before
    }

    /// Delivers `message` to every subscriber of `topic`, in subscription
    /// order, and returns the deliveries as `"subscriber:message"`.
    pub fn publish(&mut self, topic: &str, message: &M) -> Vec<String> {
        let Some(subs) = self.topics.get_mut(topic) else {
            return Vec::new();
        };
        let mut delivered = Vec::with_capacity(subs.len());
        for sub in subs.iter_mut() {
            if let Some(handler) = sub.handler.as_mut() {
                handler(topic, message);
            }
            delivered.push(format!("{}:{}", sub.subscriber, message));
        }
        delivered
    }

    /// Subscribers of `topic` in delivery order.
    pub fn subscribers(&self, topic: &str) -> Vec<String> {
        self.topics
            .get(topic)
            .map(|subs| subs.iter().map(|s| s.subscriber.clone()).collect())
            .unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::rc::Rc;

    fn msg(s: &str) -> String {
        s.to_string()
    }

    #[test]
    fn delivers_in_subscription_order() {
        let mut bus: EventBus = EventBus::new();
        bus.subscribe("b", "t");
        bus.subscribe("a", "t");
        assert_eq!(bus.publish("t", &msg("m")), vec!["b:m", "a:m"]);
    }

    #[test]
    fn duplicate_subscribe_is_ignored() {
        let mut bus: EventBus = EventBus::new();
        assert!(bus.subscribe("a", "t"));
        assert!(!bus.subscribe("a", "t"));
        assert_eq!(bus.publish("t", &msg("x")), vec!["a:x"]);
    }

    #[test]
    fn unsubscribe_stops_delivery_and_reports() {
        let mut bus: EventBus = EventBus::new();
        bus.subscribe("a", "t");
        bus.subscribe("b", "t");
        assert!(bus.unsubscribe("a", "t"));
        assert!(!bus.unsubscribe("a", "t"));
        assert!(!bus.unsubscribe("ghost", "nope"));
        assert_eq!(bus.subscribers("t"), vec!["b"]);
        assert_eq!(bus.publish("t", &msg("m")), vec!["b:m"]);
    }

    #[test]
    fn topics_are_isolated() {
        let mut bus: EventBus = EventBus::new();
        bus.subscribe("a", "x");
        assert!(bus.publish("y", &msg("m")).is_empty());
    }

    #[test]
    fn handlers_run_with_topic_and_message() {
        let seen = Rc::new(RefCell::new(Vec::new()));
        let sink = Rc::clone(&seen);
        let mut bus: EventBus<u32> = EventBus::new();
        bus.subscribe_with("counter", "n", move |topic, n| {
            sink.borrow_mut().push(format!("{topic}={n}"))
        });
        bus.publish("n", &1);
        bus.publish("n", &2);
        assert_eq!(*seen.borrow(), vec!["n=1", "n=2"]);
    }

    #[test]
    #[should_panic(expected = "already borrowed")]
    fn publishing_from_a_handler_through_a_refcell_panics() {
        let bus: Rc<RefCell<EventBus>> = Rc::new(RefCell::new(EventBus::new()));
        let inner = Rc::clone(&bus);
        bus.borrow_mut().subscribe_with("loop", "t", move |_, m| {
            inner.borrow_mut().publish("t", m);
        });
        bus.borrow_mut().publish("t", &msg("m"));
    }

    #[test]
    fn same_subscriber_on_two_topics_is_allowed() {
        let mut bus: EventBus = EventBus::new();
        assert!(bus.subscribe("a", "x"));
        assert!(bus.subscribe("a", "y"));
        assert_eq!(bus.publish("y", &msg("m")), vec!["a:m"]);
    }
}
