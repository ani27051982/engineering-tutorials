//! # Idempotent Consumer
//!
//! Brokers deliver *at least once*: a consumer that crashes before
//! acknowledging, or an acknowledgement lost on the network, makes the broker
//! send the same message again. The consumer therefore remembers the ids it
//! has processed and skips a message whose id it already knows. Two details
//! make or break it:
//!
//! 1. **Same transaction.** The id is recorded in the same transaction as the
//!    side effect. Record it first and a failing effect is lost
//!    ([`RecordFirstConsumer`] shows that bug); record it after, in a separate
//!    step, and a crash in between processes the message twice.
//! 2. **Bounded memory.** Ids are forgotten `retention_ms` after they were
//!    processed, measured on an injected [`Clock`]. The window must be longer
//!    than the broker's longest redelivery delay, because a later duplicate is
//!    processed again.
//!
//! (The outbox module has a minimal de-duplicating consumer; this one adds
//! the transaction and the retention window.)
//!
//! ```
//! use designpatterns::microservices::circuitbreaker::ManualClock;
//! use designpatterns::microservices::idempotentconsumer::*;
//! let mut billing = IdempotentMessageConsumer::new(
//!     |m: &Message, tx: &mut ConsumerTransaction| {
//!         let amount: i64 = m.body.parse().map_err(|_| "bad amount".to_string())?;
//!         tx.put("acct-1", tx.get("acct-1") + amount);
//!         Ok(())
//!     },
//!     ManualClock::new(0),
//!     60_000,
//! )
//! .unwrap();
//! assert_eq!(billing.handle(&Message::new("m1", "500")), Ok(true));
//! assert_eq!(billing.handle(&Message::new("m1", "500")), Ok(false)); // duplicate
//! assert_eq!(billing.value("acct-1"), 500);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::fmt;

pub use crate::microservices::circuitbreaker::Clock;

/// A delivered message: an id chosen by the sender and a body.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Message {
    /// De-duplication key.
    pub message_id: String,
    /// Payload.
    pub body: String,
}

impl Message {
    /// Convenience constructor.
    pub fn new(message_id: &str, body: &str) -> Self {
        Message {
            message_id: message_id.to_string(),
            body: body.to_string(),
        }
    }
}

/// `retention_ms` was 0.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidRetention;

impl fmt::Display for InvalidRetention {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("retention must be positive")
    }
}

impl std::error::Error for InvalidRetention {}

/// Writes staged by a handler; they become visible only on commit.
#[derive(Debug)]
pub struct ConsumerTransaction<'a> {
    committed: &'a BTreeMap<String, i64>,
    writes: BTreeMap<String, i64>,
}

impl<'a> ConsumerTransaction<'a> {
    fn new(committed: &'a BTreeMap<String, i64>) -> Self {
        ConsumerTransaction {
            committed,
            writes: BTreeMap::new(),
        }
    }

    /// The value of `key` as this transaction sees it (0 if absent).
    pub fn get(&self, key: &str) -> i64 {
        self.writes
            .get(key)
            .or_else(|| self.committed.get(key))
            .copied()
            .unwrap_or(0)
    }

    /// Stages `key = value`.
    pub fn put(&mut self, key: &str, value: i64) {
        self.writes.insert(key.to_string(), value);
    }

    fn into_writes(self) -> BTreeMap<String, i64> {
        self.writes
    }
}

/// Runs a handler at most once per message id within the retention window.
///
/// The handler performs the side effect through the transaction and returns
/// `Err(reason)` to fail.
pub struct IdempotentMessageConsumer<H, C> {
    handler: H,
    clock: C,
    retention_ms: u64,
    state: BTreeMap<String, i64>, // the consumer's own data (e.g. balances)
    // Remembered ids in processing order. Times only grow, so the oldest
    // entries are at the front and expiry stops at the first fresh one.
    order: VecDeque<(String, u64)>,
    processed: BTreeSet<String>,
    duplicates: usize,
}

impl<H, C> IdempotentMessageConsumer<H, C>
where
    H: FnMut(&Message, &mut ConsumerTransaction) -> Result<(), String>,
    C: Clock,
{
    /// A consumer with an empty state.
    ///
    /// # Errors
    /// [`InvalidRetention`] if `retention_ms` is 0.
    pub fn new(handler: H, clock: C, retention_ms: u64) -> Result<Self, InvalidRetention> {
        if retention_ms == 0 {
            return Err(InvalidRetention);
        }
        Ok(IdempotentMessageConsumer {
            handler,
            clock,
            retention_ms,
            state: BTreeMap::new(),
            order: VecDeque::new(),
            processed: BTreeSet::new(),
            duplicates: 0,
        })
    }

    /// Processes `message` unless its id was seen; `Ok(true)` if it ran,
    /// `Ok(false)` for a duplicate.
    ///
    /// # Errors
    /// The handler's reason. Then none of its writes are kept and the id is
    /// not recorded, so a redelivery tries again.
    pub fn handle(&mut self, message: &Message) -> Result<bool, String> {
        self.forget_expired();
        if self.processed.contains(&message.message_id) {
            self.duplicates += 1;
            return Ok(false);
        }
        let mut tx = ConsumerTransaction::new(&self.state);
        (self.handler)(message, &mut tx)?; // on error the staged writes are simply dropped
                                           // Commit: the effect and the id in one step. A real service does this
                                           // in one database transaction (a processed_messages table next to its data).
        let writes = tx.into_writes();
        self.state.extend(writes);
        self.processed.insert(message.message_id.clone());
        self.order
            .push_back((message.message_id.clone(), self.clock.now_ms()));
        Ok(true)
    }

    /// The committed value of `key` (0 if absent).
    pub fn value(&self, key: &str) -> i64 {
        self.state.get(key).copied().unwrap_or(0)
    }

    /// How many ids are remembered after forgetting expired ones.
    pub fn remembered(&mut self) -> usize {
        self.forget_expired();
        self.processed.len()
    }

    /// How many duplicate deliveries were skipped.
    pub fn duplicates(&self) -> usize {
        self.duplicates
    }

    fn forget_expired(&mut self) {
        let now = self.clock.now_ms();
        // Exactly retention_ms old is forgotten.
        while let Some((id, at)) = self.order.front() {
            if now.saturating_sub(*at) < self.retention_ms {
                break;
            }
            self.processed.remove(id);
            self.order.pop_front();
        }
    }
}

/// DO NOT COPY: records the id *before* the side effect. If the handler fails
/// after the id was recorded, the redelivery is skipped and the effect is
/// lost for good. Kept so the tests can show the bug next to the fix.
pub struct RecordFirstConsumer<H> {
    handler: H,
    state: BTreeMap<String, i64>,
    processed: BTreeSet<String>,
}

impl<H> RecordFirstConsumer<H>
where
    H: FnMut(&Message, &mut ConsumerTransaction) -> Result<(), String>,
{
    /// Wraps `handler`.
    pub fn new(handler: H) -> Self {
        RecordFirstConsumer {
            handler,
            state: BTreeMap::new(),
            processed: BTreeSet::new(),
        }
    }

    /// Records the id, then runs the handler (the wrong order).
    ///
    /// # Errors
    /// The handler's reason.
    pub fn handle(&mut self, message: &Message) -> Result<bool, String> {
        // BUG: recorded before the effect succeeded.
        if !self.processed.insert(message.message_id.clone()) {
            return Ok(false);
        }
        let mut tx = ConsumerTransaction::new(&self.state);
        (self.handler)(message, &mut tx)?;
        let writes = tx.into_writes();
        self.state.extend(writes);
        Ok(true)
    }

    /// The committed value of `key` (0 if absent).
    pub fn value(&self, key: &str) -> i64 {
        self.state.get(key).copied().unwrap_or(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::microservices::circuitbreaker::ManualClock;

    /// Body "<account>:<amount>" adds the amount to the account.
    fn credit(m: &Message, tx: &mut ConsumerTransaction) -> Result<(), String> {
        let (account, amount) = m.body.split_once(':').ok_or("bad body")?;
        let amount: i64 = amount.parse().map_err(|_| "bad amount")?;
        tx.put(account, tx.get(account) + amount);
        Ok(())
    }

    #[test]
    fn duplicate_is_skipped() {
        let mut c = IdempotentMessageConsumer::new(credit, ManualClock::new(0), 1_000).unwrap();
        assert_eq!(c.handle(&Message::new("m1", "a:500")), Ok(true));
        assert_eq!(c.handle(&Message::new("m1", "a:500")), Ok(false));
        assert_eq!((c.value("a"), c.duplicates(), c.remembered()), (500, 1, 1));
    }

    #[test]
    fn transaction_reads_its_own_writes() {
        let mut c = IdempotentMessageConsumer::new(
            |_: &Message, tx: &mut ConsumerTransaction| {
                tx.put("a", tx.get("a") + 1);
                tx.put("a", tx.get("a") + 1);
                Ok(())
            },
            ManualClock::new(0),
            1_000,
        )
        .unwrap();
        c.handle(&Message::new("m1", "")).unwrap();
        assert_eq!((c.value("a"), c.value("missing")), (2, 0));
    }

    #[test]
    fn failure_rolls_back_and_does_not_record_the_id() {
        let mut fail = true;
        let mut c = IdempotentMessageConsumer::new(
            move |m: &Message, tx: &mut ConsumerTransaction| {
                credit(m, tx)?;
                if std::mem::take(&mut fail) {
                    return Err("boom".into());
                }
                Ok(())
            },
            ManualClock::new(0),
            1_000,
        )
        .unwrap();
        assert_eq!(
            c.handle(&Message::new("m1", "a:5")),
            Err("boom".to_string())
        );
        assert_eq!((c.value("a"), c.remembered()), (0, 0));
        assert_eq!(c.handle(&Message::new("m1", "a:5")), Ok(true));
        assert_eq!(c.value("a"), 5);
    }

    #[test]
    fn ids_expire_exactly_at_the_retention_window() {
        let clock = ManualClock::new(0);
        let mut c = IdempotentMessageConsumer::new(credit, clock.clone(), 1_000).unwrap();
        c.handle(&Message::new("m1", "a:1")).unwrap();
        clock.set(999);
        assert_eq!(c.handle(&Message::new("m1", "a:1")), Ok(false));
        clock.set(1_000);
        assert_eq!(c.remembered(), 0);
        assert_eq!(c.handle(&Message::new("m1", "a:1")), Ok(true));
        assert_eq!(c.value("a"), 2);
    }

    #[test]
    fn expiry_keeps_fresh_ids_and_duplicates_do_not_refresh() {
        let clock = ManualClock::new(0);
        let mut c = IdempotentMessageConsumer::new(credit, clock.clone(), 100).unwrap();
        c.handle(&Message::new("m1", "a:1")).unwrap();
        clock.set(50);
        c.handle(&Message::new("m2", "a:1")).unwrap();
        c.handle(&Message::new("m1", "a:1")).unwrap(); // duplicate: must not refresh m1
        clock.set(100);
        assert_eq!(c.remembered(), 1);
    }

    #[test]
    fn retention_must_be_positive() {
        assert!(matches!(
            IdempotentMessageConsumer::new(credit, ManualClock::new(0), 0),
            Err(InvalidRetention)
        ));
    }

    #[test]
    fn record_first_consumer_loses_the_effect() {
        let mut fail = true;
        let mut c = RecordFirstConsumer::new(move |m: &Message, tx: &mut ConsumerTransaction| {
            if std::mem::take(&mut fail) {
                return Err("boom".into());
            }
            credit(m, tx)
        });
        assert!(c.handle(&Message::new("m1", "a:5")).is_err());
        assert_eq!(c.handle(&Message::new("m1", "a:5")), Ok(false));
        assert_eq!(c.value("a"), 0);
    }
}
