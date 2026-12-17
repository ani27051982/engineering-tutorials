//! # Transactional Outbox
//!
//! **Problem:** a service saves an order in its database *and* must tell
//! other services about it. Writing to the database and then publishing to a
//! broker is two separate actions; a crash between them loses the event, and
//! publishing first can announce an order that was never saved.
//!
//! **Solution:** write the event into an `outbox` table **in the same local
//! transaction** as the order. Either both rows exist or neither does. A
//! separate [`OutboxRelay`] later reads pending events, publishes them in
//! order and marks them sent.
//!
//! **Consequence:** delivery is *at least once*. If the publish succeeds but
//! the acknowledgement is lost, the event stays pending and is published
//! again on the next run. Consumers must therefore be idempotent, which
//! [`IdempotentConsumer`] does by remembering event ids.
//!
//! Everything here is in memory. [`OutboxStore::transaction`] gives
//! all-or-nothing semantics by running the writes against a *copy* of the
//! tables and swapping it in only on success: simple to read, O(n) per
//! transaction. Real databases use a write-ahead or undo log instead.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet};
use std::fmt;

/// Identifier of an outbox event. Increases with every event, which gives the
/// relay a natural publishing order.
pub type EventId = u64;

/// An order row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OrderRecord {
    /// Primary key.
    pub id: String,
    /// Who placed it.
    pub customer: String,
    /// Order total in cents.
    pub total_cents: u64,
}

impl OrderRecord {
    /// Convenience constructor.
    pub fn new(id: &str, customer: &str, total_cents: u64) -> Self {
        OrderRecord {
            id: id.to_string(),
            customer: customer.to_string(),
            total_cents,
        }
    }
}

/// An event row in the outbox.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutboxEvent {
    /// Unique, increasing id. Consumers de-duplicate on it.
    pub id: EventId,
    /// Topic to publish on, e.g. `"order.placed"`.
    pub topic: String,
    /// Id of the entity the event is about (the order id).
    pub aggregate_id: String,
    /// Event body (a real system would use JSON or protobuf).
    pub payload: String,
}

impl fmt::Display for OutboxEvent {
    /// `evt-<id>`, which is how the event shows up in an `EventBus` delivery log.
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "evt-{}", self.id)
    }
}

/// Delivery status of an outbox row.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EventStatus {
    /// Not yet confirmed as published.
    Pending,
    /// Published and acknowledged.
    Sent,
}

/// Errors from the store.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StoreError {
    /// An order with this id already exists (a unique-key violation).
    DuplicateOrder(String),
    /// A write failed (injected with [`OutboxStore::set_fail_event_writes`]).
    WriteFailed(String),
}

impl fmt::Display for StoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            StoreError::DuplicateOrder(id) => write!(f, "order {id} already exists"),
            StoreError::WriteFailed(why) => write!(f, "write failed: {why}"),
        }
    }
}

impl std::error::Error for StoreError {}

/// All tables of the in-memory database. Cloned to make a transaction.
#[derive(Debug, Clone, Default)]
struct Tables {
    orders: BTreeMap<String, OrderRecord>,
    // Keyed by id so iteration is in publishing order.
    outbox: BTreeMap<EventId, (OutboxEvent, EventStatus)>,
    next_event_id: EventId,
}

/// Writes made inside [`OutboxStore::transaction`]. They become visible only
/// if the whole closure returns `Ok`.
#[derive(Debug)]
pub struct Transaction {
    working: Tables,
    fail_event_writes: bool,
}

impl Transaction {
    /// Inserts an order row.
    ///
    /// # Errors
    /// [`StoreError::DuplicateOrder`] if the id is taken.
    pub fn insert_order(&mut self, order: OrderRecord) -> Result<(), StoreError> {
        if self.working.orders.contains_key(&order.id) {
            return Err(StoreError::DuplicateOrder(order.id));
        }
        self.working.orders.insert(order.id.clone(), order);
        Ok(())
    }

    /// Appends a pending event and returns its id.
    ///
    /// # Errors
    /// [`StoreError::WriteFailed`] when failure injection is on.
    pub fn append_event(
        &mut self,
        aggregate_id: &str,
        topic: &str,
        payload: &str,
    ) -> Result<EventId, StoreError> {
        if self.fail_event_writes {
            return Err(StoreError::WriteFailed("outbox table unavailable".into()));
        }
        self.working.next_event_id += 1;
        let id = self.working.next_event_id;
        let event = OutboxEvent {
            id,
            topic: topic.to_string(),
            aggregate_id: aggregate_id.to_string(),
            payload: payload.to_string(),
        };
        self.working
            .outbox
            .insert(id, (event, EventStatus::Pending));
        Ok(id)
    }
}

/// The service's database: an orders table and an outbox table.
///
/// ```
/// use designpatterns::microservices::outbox::*;
/// let mut store = OutboxStore::new();
/// let id = store.place_order(OrderRecord::new("o1", "ann", 1_000)).unwrap();
/// assert_eq!(store.pending_events()[0].id, id);
///
/// // A failing event write rolls back the order write too.
/// store.set_fail_event_writes(true);
/// assert!(store.place_order(OrderRecord::new("o2", "bob", 500)).is_err());
/// assert!(store.order("o2").is_none());
/// ```
#[derive(Debug, Default)]
pub struct OutboxStore {
    tables: Tables,
    fail_event_writes: bool,
}

impl OutboxStore {
    /// Empty tables.
    pub fn new() -> Self {
        Self::default()
    }

    /// Failure injection: while `true`, every [`Transaction::append_event`] fails.
    pub fn set_fail_event_writes(&mut self, fail: bool) {
        self.fail_event_writes = fail;
    }

    /// Runs `writes` atomically: all of its changes are committed if it
    /// returns `Ok`, none of them if it returns `Err`.
    ///
    /// # Errors
    /// Whatever `writes` returns; the store is then unchanged.
    pub fn transaction<T>(
        &mut self,
        writes: impl FnOnce(&mut Transaction) -> Result<T, StoreError>,
    ) -> Result<T, StoreError> {
        let mut tx = Transaction {
            working: self.tables.clone(),
            fail_event_writes: self.fail_event_writes,
        };
        let value = writes(&mut tx)?;
        // Commit: one assignment, so no reader can see half of it.
        self.tables = tx.working;
        Ok(value)
    }

    /// Saves `order` and its `order.placed` event in one transaction.
    ///
    /// # Errors
    /// Any [`StoreError`]; then neither row is written.
    pub fn place_order(&mut self, order: OrderRecord) -> Result<EventId, StoreError> {
        self.transaction(|tx| {
            let payload = format!("{}:{}:{}", order.id, order.customer, order.total_cents);
            let aggregate = order.id.clone();
            tx.insert_order(order)?;
            tx.append_event(&aggregate, "order.placed", &payload)
        })
    }

    /// Looks up an order.
    pub fn order(&self, id: &str) -> Option<&OrderRecord> {
        self.tables.orders.get(id)
    }

    /// Number of stored orders.
    pub fn order_count(&self) -> usize {
        self.tables.orders.len()
    }

    /// Pending events, oldest first.
    pub fn pending_events(&self) -> Vec<OutboxEvent> {
        self.tables
            .outbox
            .values()
            .filter(|(_, status)| *status == EventStatus::Pending)
            .map(|(event, _)| event.clone())
            .collect()
    }

    /// Status of one event, or `None` if the id is unknown.
    pub fn event_status(&self, id: EventId) -> Option<EventStatus> {
        self.tables.outbox.get(&id).map(|(_, status)| *status)
    }

    /// Number of events in the outbox, whatever their status.
    pub fn event_count(&self) -> usize {
        self.tables.outbox.len()
    }

    /// Marks an event as sent. Returns `false` if the id is unknown.
    pub fn mark_sent(&mut self, id: EventId) -> bool {
        match self.tables.outbox.get_mut(&id) {
            Some((_, status)) => {
                *status = EventStatus::Sent;
                true
            }
            None => false,
        }
    }
}

/// The broker could not (or did not confirm that it could) take the event.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PublishError(pub String);

impl fmt::Display for PublishError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "publish failed: {}", self.0)
    }
}

impl std::error::Error for PublishError {}

/// Where the relay sends events (a message broker in real life).
/// Implemented for any `FnMut(&OutboxEvent) -> Result<(), PublishError>`.
pub trait EventPublisher {
    /// Publishes one event.
    ///
    /// # Errors
    /// [`PublishError`] if the broker did not acknowledge the event.
    fn publish(&mut self, event: &OutboxEvent) -> Result<(), PublishError>;
}

impl<F: FnMut(&OutboxEvent) -> Result<(), PublishError>> EventPublisher for F {
    fn publish(&mut self, event: &OutboxEvent) -> Result<(), PublishError> {
        self(event)
    }
}

/// Result of one relay run.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RelayReport {
    /// Ids published and marked sent in this run, in order.
    pub published: Vec<EventId>,
    /// The event that failed (and stopped the run), if any.
    pub failed: Option<(EventId, PublishError)>,
}

/// Moves pending events from the outbox to a publisher.
#[derive(Debug, Default, Clone)]
pub struct OutboxRelay {
    total_published: usize,
}

impl OutboxRelay {
    /// A relay that has published nothing yet.
    pub fn new() -> Self {
        Self::default()
    }

    /// Total events marked sent by this relay over all runs.
    pub fn total_published(&self) -> usize {
        self.total_published
    }

    /// Publishes pending events oldest first and marks each one sent.
    ///
    /// Stops at the first failure and leaves that event (and every later
    /// one) pending. Skipping ahead would let consumers see `order.shipped`
    /// before `order.placed`; stopping keeps the order and lets the next run
    /// retry from the same point.
    pub fn run_once(
        &mut self,
        store: &mut OutboxStore,
        publisher: &mut impl EventPublisher,
    ) -> RelayReport {
        let mut report = RelayReport::default();
        for event in store.pending_events() {
            match publisher.publish(&event) {
                Ok(()) => {
                    store.mark_sent(event.id);
                    self.total_published += 1;
                    report.published.push(event.id);
                }
                Err(e) => {
                    report.failed = Some((event.id, e));
                    break;
                }
            }
        }
        report
    }
}

/// Processes each event id at most once, however often it is delivered.
#[derive(Debug, Default, Clone)]
pub struct IdempotentConsumer {
    seen: BTreeSet<EventId>,
    processed: Vec<OutboxEvent>,
    duplicates: usize,
}

impl IdempotentConsumer {
    /// A consumer that has seen nothing.
    pub fn new() -> Self {
        Self::default()
    }

    /// Handles a delivery. Returns `true` if the event was new and processed,
    /// `false` if it was a duplicate and ignored.
    ///
    /// The seen-set lives in memory here; a real consumer stores processed ids
    /// in the same transaction as its own side effects.
    pub fn handle(&mut self, event: &OutboxEvent) -> bool {
        if !self.seen.insert(event.id) {
            self.duplicates += 1;
            return false;
        }
        self.processed.push(event.clone());
        true
    }

    /// Events processed, in arrival order, each once.
    pub fn processed(&self) -> &[OutboxEvent] {
        &self.processed
    }

    /// How many duplicate deliveries were ignored.
    pub fn duplicates(&self) -> usize {
        self.duplicates
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn order(id: &str) -> OrderRecord {
        OrderRecord::new(id, "ann", 100)
    }

    #[test]
    fn order_and_event_commit_together() {
        let mut store = OutboxStore::new();
        let id = store.place_order(order("o1")).unwrap();
        assert_eq!(store.order("o1"), Some(&order("o1")));
        assert_eq!(store.event_status(id), Some(EventStatus::Pending));
        let event = &store.pending_events()[0];
        assert_eq!(
            (event.topic.as_str(), event.payload.as_str()),
            ("order.placed", "o1:ann:100")
        );
        assert_eq!(event.to_string(), "evt-1");
    }

    #[test]
    fn failed_event_write_rolls_back_the_order() {
        let mut store = OutboxStore::new();
        store.set_fail_event_writes(true);
        assert!(matches!(
            store.place_order(order("o1")),
            Err(StoreError::WriteFailed(_))
        ));
        assert_eq!(store.order_count(), 0);
        assert_eq!(store.event_count(), 0);
        store.set_fail_event_writes(false);
        assert_eq!(
            store.place_order(order("o1")),
            Ok(1),
            "ids are not burned by a rollback"
        );
    }

    #[test]
    fn duplicate_order_writes_nothing() {
        let mut store = OutboxStore::new();
        store.place_order(order("o1")).unwrap();
        assert_eq!(
            store.place_order(order("o1")),
            Err(StoreError::DuplicateOrder("o1".into()))
        );
        assert_eq!(store.event_count(), 1);
    }

    #[test]
    fn relay_publishes_in_order_and_marks_sent() {
        let mut store = OutboxStore::new();
        for id in ["a", "b", "c"] {
            store.place_order(order(id)).unwrap();
        }
        let mut seen = Vec::new();
        let mut relay = OutboxRelay::new();
        let report = relay.run_once(&mut store, &mut |e: &OutboxEvent| {
            seen.push(e.aggregate_id.clone());
            Ok(())
        });
        assert_eq!(report.published, vec![1, 2, 3]);
        assert_eq!(seen, vec!["a", "b", "c"]);
        assert!(store.pending_events().is_empty());
        let again = relay.run_once(&mut store, &mut |_: &OutboxEvent| Ok(()));
        assert!(again.published.is_empty());
        assert_eq!(relay.total_published(), 3);
    }

    #[test]
    fn publish_failure_leaves_event_pending_and_stops() {
        let mut store = OutboxStore::new();
        for id in ["a", "b", "c"] {
            store.place_order(order(id)).unwrap();
        }
        let mut relay = OutboxRelay::new();
        let report = relay.run_once(&mut store, &mut |e: &OutboxEvent| {
            if e.id == 2 {
                Err(PublishError("broker down".into()))
            } else {
                Ok(())
            }
        });
        assert_eq!(report.published, vec![1]);
        assert_eq!(report.failed, Some((2, PublishError("broker down".into()))));
        assert_eq!(
            store.event_status(3),
            Some(EventStatus::Pending),
            "later events wait"
        );
        let retry = relay.run_once(&mut store, &mut |_: &OutboxEvent| Ok(()));
        assert_eq!(retry.published, vec![2, 3]);
    }

    #[test]
    fn consumer_ignores_duplicates() {
        let mut consumer = IdempotentConsumer::new();
        let event = OutboxEvent {
            id: 7,
            topic: "t".into(),
            aggregate_id: "o".into(),
            payload: "p".into(),
        };
        assert!(consumer.handle(&event));
        assert!(!consumer.handle(&event));
        assert_eq!(consumer.processed().len(), 1);
        assert_eq!(consumer.duplicates(), 1);
    }

    #[test]
    fn mark_sent_unknown_id_is_false() {
        let mut store = OutboxStore::new();
        assert!(!store.mark_sent(99));
        assert_eq!(store.event_status(99), None);
    }
}
