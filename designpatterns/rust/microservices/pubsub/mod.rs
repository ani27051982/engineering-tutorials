//! # Publish-Subscribe (broker)
//!
//! An asynchronous broker. Publishers send to topics such as
//! `orders.created`; each subscription has a pattern and **its own queue**,
//! so every matching subscription gets its own copy (fan-out). Consumers
//! pull with [`PubSubBroker::poll`], acknowledge with [`PubSubBroker::ack`],
//! and anything not acknowledged within the visibility timeout is delivered
//! again (at-least-once delivery).
//!
//! Compare the `behavioral::observer` event bus: that one calls every
//! handler synchronously inside `publish`, and nothing is stored. Here
//! `publish` only enqueues; consumers read later, at their own pace, and a
//! consumer that crashes before `ack` gets the message again.
//!
//! * Topics and patterns are dot-separated segments; no segment may be
//!   empty, a topic may not contain `*`, and in a pattern a segment
//!   containing `*` must be exactly `*`.
//! * `*` matches exactly one segment: `orders.*` matches `orders.created`,
//!   not `orders` nor `orders.created.eu`.
//! * `poll` scans from the oldest message and takes those that are ready or
//!   whose visibility timeout has passed (`visible_at <= now`), so a
//!   redelivered message comes before newer ones.
//!
//! No dead-letter queue and no retention for late subscribers (see the
//! README). Behaviour matches `designpatterns/fixtures/regression/pubsub.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

pub use crate::microservices::circuitbreaker::{Clock, ManualClock};

/// Why a broker operation failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PubSubError {
    /// An empty segment, a `*` in a topic, or `*` mixed into a pattern segment.
    InvalidTopic(String),
    /// No subscription with this name.
    UnknownSubscription(String),
    /// The subscription name is taken.
    DuplicateSubscription(String),
    /// A visibility timeout or `max_messages` below 1, or a blank name.
    InvalidArgument(String),
}

impl fmt::Display for PubSubError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            PubSubError::InvalidTopic(t) => write!(f, "invalid topic or pattern {t:?}"),
            PubSubError::UnknownSubscription(s) => write!(f, "unknown subscription {s}"),
            PubSubError::DuplicateSubscription(s) => write!(f, "subscription {s} exists"),
            PubSubError::InvalidArgument(m) => write!(f, "invalid argument: {m}"),
        }
    }
}

impl std::error::Error for PubSubError {}

/// A delivered message. `attempt` is 1 on the first delivery, 2 on the
/// first redelivery, ...
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Message {
    /// Broker-wide id: `m1`, `m2`, ...
    pub id: String,
    /// The topic it was published to.
    pub topic: String,
    /// The payload.
    pub payload: String,
    /// Delivery attempt.
    pub attempt: u32,
}

/// Whether `pattern` matches `topic`: `*` matches exactly one segment, every
/// other segment must be equal. Comparing segment counts first is what stops
/// `orders.*` from matching `orders` or `orders.created.eu`.
///
/// ```
/// use designpatterns::microservices::pubsub::topic_matches;
/// assert!(topic_matches("orders.*", "orders.created"));
/// assert!(!topic_matches("orders.*", "orders.created.eu"));
/// assert!(!topic_matches("orders.*", "orders"));
/// ```
pub fn topic_matches(pattern: &str, topic: &str) -> bool {
    let p: Vec<&str> = pattern.split('.').collect();
    let t: Vec<&str> = topic.split('.').collect();
    p.len() == t.len() && p.iter().zip(&t).all(|(a, b)| *a == "*" || a == b)
}

fn validate(name: &str, allow_wildcard: bool) -> Result<(), PubSubError> {
    for segment in name.split('.') {
        let bad_wildcard = segment.contains('*') && (!allow_wildcard || segment != "*");
        if segment.is_empty() || bad_wildcard {
            return Err(PubSubError::InvalidTopic(name.to_string()));
        }
    }
    Ok(())
}

/// A message copy inside one subscription's queue.
#[derive(Debug, Clone)]
struct Entry {
    id: String,
    topic: String,
    payload: String,
    attempts: u32,
    // 0 = visible now; after a delivery, the time it becomes visible again.
    visible_at: u64,
}

#[derive(Debug, Clone)]
struct Subscription {
    pattern: String,
    queue: Vec<Entry>,
}

/// An in-memory broker with topics, subscriptions, pull, ack and redelivery.
///
/// ```
/// use designpatterns::microservices::pubsub::*;
/// let clock = ManualClock::new(0);
/// let mut broker = PubSubBroker::new(1_000, clock.clone()).unwrap();
/// broker.subscribe("billing", "orders.*").unwrap();
/// let id = broker.publish("orders.created", "o-1").unwrap();
/// assert_eq!(broker.poll("billing", 10).unwrap()[0].attempt, 1);
/// clock.advance(1_000); // not acknowledged in time
/// assert_eq!(broker.poll("billing", 10).unwrap()[0].attempt, 2);
/// assert!(broker.ack("billing", &id).unwrap());
/// ```
#[derive(Debug)]
pub struct PubSubBroker<C: Clock> {
    visibility_timeout_ms: u64,
    clock: C,
    subscriptions: BTreeMap<String, Subscription>,
    next_id: u64,
}

impl<C: Clock> PubSubBroker<C> {
    /// An empty broker. The visibility timeout must be at least 1 ms.
    pub fn new(visibility_timeout_ms: u64, clock: C) -> Result<Self, PubSubError> {
        if visibility_timeout_ms < 1 {
            return Err(PubSubError::InvalidArgument(
                "visibility timeout must be >= 1".into(),
            ));
        }
        Ok(PubSubBroker {
            visibility_timeout_ms,
            clock,
            subscriptions: BTreeMap::new(),
            next_id: 0,
        })
    }

    fn get_mut(&mut self, name: &str) -> Result<&mut Subscription, PubSubError> {
        self.subscriptions
            .get_mut(name)
            .ok_or_else(|| PubSubError::UnknownSubscription(name.to_string()))
    }

    /// Creates a subscription with its own empty queue. Only messages
    /// published afterwards are delivered to it.
    pub fn subscribe(&mut self, subscription: &str, pattern: &str) -> Result<(), PubSubError> {
        if subscription.trim().is_empty() {
            return Err(PubSubError::InvalidArgument(
                "subscription name must not be blank".into(),
            ));
        }
        validate(pattern, true)?;
        if self.subscriptions.contains_key(subscription) {
            return Err(PubSubError::DuplicateSubscription(subscription.to_string()));
        }
        self.subscriptions.insert(
            subscription.to_string(),
            Subscription {
                pattern: pattern.to_string(),
                queue: Vec::new(),
            },
        );
        Ok(())
    }

    /// Removes a subscription and drops its queue; returns whether it existed.
    pub fn unsubscribe(&mut self, subscription: &str) -> bool {
        self.subscriptions.remove(subscription).is_some()
    }

    /// Publishes and returns the message id. A copy goes to every matching
    /// subscription; with none, the message is dropped.
    pub fn publish(&mut self, topic: &str, payload: &str) -> Result<String, PubSubError> {
        validate(topic, false)?;
        self.next_id += 1;
        let id = format!("m{}", self.next_id);
        for sub in self.subscriptions.values_mut() {
            if topic_matches(&sub.pattern, topic) {
                // A copy per subscription: acking in one queue must not
                // remove the message from another.
                sub.queue.push(Entry {
                    id: id.clone(),
                    topic: topic.to_string(),
                    payload: payload.to_string(),
                    attempts: 0,
                    visible_at: 0,
                });
            }
        }
        Ok(id)
    }

    /// Returns up to `max_messages` visible messages, oldest first. Each one
    /// becomes invisible until `now + visibility_timeout_ms` and its attempt
    /// grows by one.
    pub fn poll(
        &mut self,
        subscription: &str,
        max_messages: usize,
    ) -> Result<Vec<Message>, PubSubError> {
        if max_messages < 1 {
            return Err(PubSubError::InvalidArgument(
                "max_messages must be >= 1".into(),
            ));
        }
        let now = self.clock.now_ms();
        let timeout = self.visibility_timeout_ms;
        let sub = self.get_mut(subscription)?;
        let mut out = Vec::new();
        // Publish order: a redelivered message comes before newer ones.
        for entry in sub.queue.iter_mut() {
            if out.len() == max_messages {
                break;
            }
            if entry.visible_at <= now {
                entry.attempts += 1;
                entry.visible_at = now + timeout;
                out.push(Message {
                    id: entry.id.clone(),
                    topic: entry.topic.clone(),
                    payload: entry.payload.clone(),
                    attempt: entry.attempts,
                });
            }
        }
        Ok(out)
    }

    /// Acknowledges a delivered message: it is removed and `true` returned.
    /// Unknown, already acknowledged or never delivered ids give `false`.
    pub fn ack(&mut self, subscription: &str, message_id: &str) -> Result<bool, PubSubError> {
        let sub = self.get_mut(subscription)?;
        // Only a delivered message can be acked: acking one nobody has seen
        // would silently drop it.
        match sub
            .queue
            .iter()
            .position(|e| e.id == message_id && e.attempts >= 1)
        {
            Some(i) => {
                sub.queue.remove(i);
                Ok(true)
            }
            None => Ok(false),
        }
    }

    /// Messages still in the queue (waiting or in flight).
    pub fn pending_count(&self, subscription: &str) -> Result<usize, PubSubError> {
        self.subscriptions
            .get(subscription)
            .map(|s| s.queue.len())
            .ok_or_else(|| PubSubError::UnknownSubscription(subscription.to_string()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn broker(timeout: u64) -> (ManualClock, PubSubBroker<ManualClock>) {
        let clock = ManualClock::new(0);
        (clock.clone(), PubSubBroker::new(timeout, clock).unwrap())
    }

    fn ids(messages: &[Message]) -> Vec<&str> {
        messages.iter().map(|m| m.id.as_str()).collect()
    }

    #[test]
    fn wildcard_matches_exactly_one_segment() {
        assert!(topic_matches("orders.*", "orders.created"));
        assert!(topic_matches("*.created", "orders.created"));
        assert!(topic_matches("orders.*.eu", "orders.created.eu"));
        assert!(!topic_matches("orders.*", "orders"));
        assert!(!topic_matches("orders.*", "orders.created.eu"));
        assert!(!topic_matches("orders.created", "orders.cancelled"));
    }

    #[test]
    fn every_subscription_gets_its_own_copy() {
        let (_, mut b) = broker(1_000);
        b.subscribe("billing", "orders.created").unwrap();
        b.subscribe("email", "orders.*").unwrap();
        b.subscribe("other", "users.*").unwrap();
        let id = b.publish("orders.created", "o-1").unwrap();
        for s in ["billing", "email"] {
            let got = b.poll(s, 10).unwrap();
            assert_eq!(
                got,
                [Message {
                    id: id.clone(),
                    topic: "orders.created".into(),
                    payload: "o-1".into(),
                    attempt: 1
                }]
            );
        }
        assert_eq!(b.pending_count("other").unwrap(), 0);
    }

    #[test]
    fn message_without_subscribers_is_dropped() {
        let (_, mut b) = broker(1_000);
        assert_eq!(b.publish("orders.created", "lost").unwrap(), "m1");
        b.subscribe("late", "orders.*").unwrap();
        assert!(b.poll("late", 10).unwrap().is_empty());
    }

    #[test]
    fn in_flight_messages_are_invisible_until_the_timeout() {
        let (clock, mut b) = broker(1_000);
        b.subscribe("s", "a").unwrap();
        b.publish("a", "x").unwrap();
        assert_eq!(b.poll("s", 1).unwrap().len(), 1);
        clock.set(999);
        assert!(b.poll("s", 1).unwrap().is_empty());
        clock.set(1_000);
        assert_eq!(b.poll("s", 1).unwrap()[0].attempt, 2);
    }

    #[test]
    fn redelivered_message_comes_before_newer_ones() {
        let (clock, mut b) = broker(100);
        b.subscribe("w", "jobs.*").unwrap();
        for t in ["jobs.a", "jobs.b", "jobs.c"] {
            b.publish(t, "p").unwrap();
        }
        assert_eq!(ids(&b.poll("w", 2).unwrap()), ["m1", "m2"]);
        assert_eq!(ids(&b.poll("w", 2).unwrap()), ["m3"]);
        clock.set(100);
        assert_eq!(ids(&b.poll("w", 5).unwrap()), ["m1", "m2", "m3"]);
    }

    #[test]
    fn ack_rules() {
        let (_, mut b) = broker(1_000);
        b.subscribe("s", "a").unwrap();
        b.publish("a", "x").unwrap();
        assert!(!b.ack("s", "m1").unwrap(), "never delivered");
        b.poll("s", 1).unwrap();
        assert!(b.ack("s", "m1").unwrap());
        assert!(!b.ack("s", "m1").unwrap(), "already acked");
        assert!(!b.ack("s", "m9").unwrap());
        assert_eq!(b.pending_count("s").unwrap(), 0);
    }

    #[test]
    fn errors() {
        let (_, mut b) = broker(1_000);
        b.subscribe("s", "a.b").unwrap();
        assert!(matches!(
            b.subscribe("s", "c"),
            Err(PubSubError::DuplicateSubscription(_))
        ));
        assert!(matches!(
            b.subscribe("t", "a.b*"),
            Err(PubSubError::InvalidTopic(_))
        ));
        assert!(matches!(
            b.subscribe("t", "a..b"),
            Err(PubSubError::InvalidTopic(_))
        ));
        assert!(matches!(
            b.publish("a.*", "x"),
            Err(PubSubError::InvalidTopic(_))
        ));
        assert!(matches!(
            b.publish("", "x"),
            Err(PubSubError::InvalidTopic(_))
        ));
        assert!(matches!(
            b.poll("s", 0),
            Err(PubSubError::InvalidArgument(_))
        ));
        assert!(matches!(
            b.poll("nobody", 1),
            Err(PubSubError::UnknownSubscription(_))
        ));
        assert!(matches!(
            b.ack("nobody", "m1"),
            Err(PubSubError::UnknownSubscription(_))
        ));
        assert!(matches!(
            b.pending_count("nobody"),
            Err(PubSubError::UnknownSubscription(_))
        ));
        assert!(PubSubBroker::new(0, ManualClock::new(0)).is_err());
    }

    #[test]
    fn unsubscribe_drops_the_queue() {
        let (_, mut b) = broker(1_000);
        b.subscribe("s", "a").unwrap();
        b.publish("a", "x").unwrap();
        assert!(b.unsubscribe("s"));
        assert!(!b.unsubscribe("s"));
        assert!(b.pending_count("s").is_err());
    }
}
