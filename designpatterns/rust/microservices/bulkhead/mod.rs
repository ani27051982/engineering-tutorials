//! # Bulkhead
//!
//! Isolates each downstream dependency in its own pool of concurrent-call
//! slots, the way a ship's bulkheads split the hull so one leak cannot sink
//! the whole ship:
//!
//! ```text
//! acquire(id) --slot free--------------------> Active   (runs now)
//!             --all slots busy, queue has room-> Queued   (FIFO, waits)
//!             --all slots busy, queue full----> Rejected (fail fast, counted)
//! release(id) --queue not empty--> the OLDEST queued call becomes Active
//! ```
//!
//! Every [`Bulkhead`] has its own slots, so a slow `payments` dependency that
//! holds all of its slots cannot take any of `catalog`'s; the
//! [`BulkheadRegistry`] keeps one bulkhead per downstream name.
//!
//! `acquire`/`release` model calls that span time (start now, finish later),
//! which is how the queue becomes visible in a deterministic, single-threaded
//! lesson. [`Bulkhead::execute`] wraps one ordinary synchronous call: a caller
//! that cannot wait is rejected instead of queued. Behaviour matches
//! `designpatterns/fixtures/regression/bulkhead.json`.
//!
//! Limits are `usize`, so the "negative queue size" error of the other
//! languages cannot even be written here; `max_concurrent == 0` is still an
//! error.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, VecDeque};
use std::fmt;

/// What [`Bulkhead::acquire`] did with a call.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Admission {
    /// The call holds a slot and may run now.
    Active,
    /// Every slot is busy; the call waits in the FIFO queue.
    Queued,
    /// Slots and queue are full; the call was turned away (and counted).
    Rejected,
}

impl Admission {
    /// Lower-case name used in the fixtures, e.g. `"queued"`.
    pub fn as_str(self) -> &'static str {
        match self {
            Admission::Active => "active",
            Admission::Queued => "queued",
            Admission::Rejected => "rejected",
        }
    }
}

impl fmt::Display for Admission {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Everything a bulkhead or the registry can refuse.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BulkheadError {
    /// [`Bulkhead::execute`] found no free slot; the operation did not run.
    Full {
        /// The bulkhead that was full.
        name: String,
    },
    /// `max_concurrent` was 0.
    InvalidConfig,
    /// `acquire` with an id that is already active or queued.
    DuplicateCall(String),
    /// `release` of an id that is not active (unknown, or only queued).
    NotActive(String),
    /// The registry already has a bulkhead with this name.
    DuplicateName(String),
    /// The registry has no bulkhead with this name.
    UnknownName(String),
}

impl fmt::Display for BulkheadError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            BulkheadError::Full { name } => write!(f, "bulkhead {name:?} is full"),
            BulkheadError::InvalidConfig => write!(f, "max_concurrent must be >= 1"),
            BulkheadError::DuplicateCall(id) => write!(f, "call {id:?} is already admitted"),
            BulkheadError::NotActive(id) => write!(f, "call {id:?} is not active"),
            BulkheadError::DuplicateName(n) => write!(f, "bulkhead {n:?} already registered"),
            BulkheadError::UnknownName(n) => write!(f, "no bulkhead named {n:?}"),
        }
    }
}

impl std::error::Error for BulkheadError {}

/// `max_concurrent` slots plus a FIFO queue of at most `max_queue` waiting calls.
///
/// Invariant: the queue is only non-empty while every slot is taken, so a
/// new call can never overtake one that is already waiting.
///
/// ```
/// use designpatterns::microservices::bulkhead::*;
/// let mut payments = Bulkhead::new("payments", 1, 1)?;
/// assert_eq!(payments.acquire("a")?, Admission::Active);
/// assert_eq!(payments.acquire("b")?, Admission::Queued);
/// assert_eq!(payments.acquire("c")?, Admission::Rejected);
/// assert_eq!(payments.release("a")?, Some("b".to_string()));
/// # Ok::<(), BulkheadError>(())
/// ```
#[derive(Debug, Clone)]
pub struct Bulkhead {
    name: String,
    max_concurrent: usize,
    max_queue: usize,
    active: Vec<String>,
    queue: VecDeque<String>,
    rejected: u64,
    next_internal_id: u64,
}

impl Bulkhead {
    /// An empty bulkhead.
    ///
    /// # Errors
    /// [`BulkheadError::InvalidConfig`] if `max_concurrent` is 0.
    pub fn new(name: &str, max_concurrent: usize, max_queue: usize) -> Result<Self, BulkheadError> {
        if max_concurrent == 0 {
            return Err(BulkheadError::InvalidConfig);
        }
        Ok(Bulkhead {
            name: name.to_string(),
            max_concurrent,
            max_queue,
            active: Vec::new(),
            queue: VecDeque::new(),
            rejected: 0,
            next_internal_id: 0,
        })
    }

    /// The dependency this bulkhead protects.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Number of slots.
    pub fn max_concurrent(&self) -> usize {
        self.max_concurrent
    }

    /// Calls holding a slot right now.
    pub fn active_count(&self) -> usize {
        self.active.len()
    }

    /// Calls waiting for a slot.
    pub fn queued_count(&self) -> usize {
        self.queue.len()
    }

    /// Calls turned away since the bulkhead was created.
    pub fn rejected_count(&self) -> u64 {
        self.rejected
    }

    /// True when every slot is taken (a health check reports this).
    pub fn is_saturated(&self) -> bool {
        self.active.len() == self.max_concurrent
    }

    fn contains(&self, id: &str) -> bool {
        self.active.iter().any(|a| a == id) || self.queue.iter().any(|q| q == id)
    }

    /// Admits, queues or rejects the call `id`. Rejection is a normal answer,
    /// not an error.
    ///
    /// # Errors
    /// [`BulkheadError::DuplicateCall`] if `id` is already active or queued.
    pub fn acquire(&mut self, id: &str) -> Result<Admission, BulkheadError> {
        if self.contains(id) {
            return Err(BulkheadError::DuplicateCall(id.to_string()));
        }
        if self.active.len() < self.max_concurrent {
            self.active.push(id.to_string());
            Ok(Admission::Active)
        } else if self.queue.len() < self.max_queue {
            self.queue.push_back(id.to_string());
            Ok(Admission::Queued)
        } else {
            self.rejected += 1;
            Ok(Admission::Rejected)
        }
    }

    /// Frees the slot of the active call `id` and returns the id of the
    /// oldest queued call, which now holds that slot (`None` if nobody waited).
    ///
    /// # Errors
    /// [`BulkheadError::NotActive`] if `id` is not active.
    pub fn release(&mut self, id: &str) -> Result<Option<String>, BulkheadError> {
        let pos = self
            .active
            .iter()
            .position(|a| a == id)
            .ok_or_else(|| BulkheadError::NotActive(id.to_string()))?;
        self.active.remove(pos);
        // Hand the slot over directly instead of letting callers race for it:
        // FIFO is what makes the queue fair.
        let promoted = self.queue.pop_front();
        if let Some(p) = &promoted {
            self.active.push(p.clone());
        }
        Ok(promoted)
    }

    /// Runs `operation` in a free slot and always releases the slot
    /// afterwards, also when the operation fails.
    ///
    /// The outer `Result` says whether the bulkhead admitted the call; the
    /// inner one is the operation's own result (like `tokio::time::timeout`).
    ///
    /// # Errors
    /// [`BulkheadError::Full`] (counted as a rejection, `operation` not run)
    /// when no slot is free: a synchronous caller cannot wait in the queue.
    pub fn execute<T, E>(
        &mut self,
        operation: impl FnOnce() -> Result<T, E>,
    ) -> Result<Result<T, E>, BulkheadError> {
        // A free slot implies an empty queue (the invariant), so taking it
        // here never overtakes a waiting call.
        if self.active.len() >= self.max_concurrent {
            self.rejected += 1;
            return Err(BulkheadError::Full {
                name: self.name.clone(),
            });
        }
        // The NUL prefix keeps internal ids apart from any id a caller uses.
        self.next_internal_id += 1;
        let id = format!("\0execute-{}", self.next_internal_id);
        self.active.push(id.clone());
        let _slot = Slot { bulkhead: self, id }; // released on return, and when `operation` panics
        Ok(operation())
    }
}

/// The slot of one running `execute` call; dropping it gives the slot back.
struct Slot<'a> {
    bulkhead: &'a mut Bulkhead,
    id: String,
}

impl Drop for Slot<'_> {
    fn drop(&mut self) {
        // Cannot fail: only this guard knows the id, and it releases once.
        let _ = self.bulkhead.release(&self.id);
    }
}

/// One [`Bulkhead`] per downstream dependency, looked up by name.
#[derive(Debug, Clone, Default)]
pub struct BulkheadRegistry {
    bulkheads: BTreeMap<String, Bulkhead>,
}

impl BulkheadRegistry {
    /// An empty registry.
    pub fn new() -> Self {
        Self::default()
    }

    /// Creates the bulkhead for `name` and returns it.
    ///
    /// # Errors
    /// [`BulkheadError::DuplicateName`] or [`BulkheadError::InvalidConfig`].
    pub fn register(
        &mut self,
        name: &str,
        max_concurrent: usize,
        max_queue: usize,
    ) -> Result<&mut Bulkhead, BulkheadError> {
        if self.bulkheads.contains_key(name) {
            return Err(BulkheadError::DuplicateName(name.to_string()));
        }
        let bulkhead = Bulkhead::new(name, max_concurrent, max_queue)?;
        Ok(self.bulkheads.entry(name.to_string()).or_insert(bulkhead))
    }

    /// The bulkhead for `name`.
    ///
    /// # Errors
    /// [`BulkheadError::UnknownName`] if it was never registered.
    pub fn get(&self, name: &str) -> Result<&Bulkhead, BulkheadError> {
        self.bulkheads
            .get(name)
            .ok_or_else(|| BulkheadError::UnknownName(name.to_string()))
    }

    /// The bulkhead for `name`, mutably (to acquire, release or execute).
    ///
    /// # Errors
    /// [`BulkheadError::UnknownName`] if it was never registered.
    pub fn get_mut(&mut self, name: &str) -> Result<&mut Bulkhead, BulkheadError> {
        self.bulkheads
            .get_mut(name)
            .ok_or_else(|| BulkheadError::UnknownName(name.to_string()))
    }

    /// All registered names, sorted.
    pub fn names(&self) -> Vec<String> {
        self.bulkheads.keys().cloned().collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fills_slots_then_queue_then_rejects() {
        let mut b = Bulkhead::new("payments", 2, 1).unwrap();
        assert_eq!(b.acquire("p1"), Ok(Admission::Active));
        assert_eq!(b.acquire("p2"), Ok(Admission::Active));
        assert_eq!(b.acquire("p3"), Ok(Admission::Queued));
        assert_eq!(b.acquire("p4"), Ok(Admission::Rejected));
        assert_eq!(
            (b.active_count(), b.queued_count(), b.rejected_count()),
            (2, 1, 1)
        );
        assert!(b.is_saturated());
    }

    #[test]
    fn release_promotes_oldest_queued_call() {
        let mut b = Bulkhead::new("payments", 1, 2).unwrap();
        for id in ["a", "b", "c"] {
            b.acquire(id).unwrap();
        }
        assert_eq!(b.release("a"), Ok(Some("b".into())));
        assert_eq!(b.release("b"), Ok(Some("c".into())));
        assert_eq!(b.release("c"), Ok(None));
        assert!(!b.is_saturated());
    }

    #[test]
    fn invalid_config_and_bad_ids_fail() {
        assert_eq!(
            Bulkhead::new("x", 0, 1).unwrap_err(),
            BulkheadError::InvalidConfig
        );
        let mut b = Bulkhead::new("x", 1, 1).unwrap();
        b.acquire("a").unwrap();
        b.acquire("b").unwrap();
        assert_eq!(
            b.acquire("a"),
            Err(BulkheadError::DuplicateCall("a".into()))
        );
        assert_eq!(
            b.acquire("b"),
            Err(BulkheadError::DuplicateCall("b".into()))
        );
        assert_eq!(b.release("b"), Err(BulkheadError::NotActive("b".into())));
        assert_eq!(
            b.release("nobody"),
            Err(BulkheadError::NotActive("nobody".into()))
        );
    }

    #[test]
    fn rejected_id_may_try_again() {
        let mut b = Bulkhead::new("catalog", 1, 0).unwrap();
        b.acquire("a").unwrap();
        assert_eq!(b.acquire("b"), Ok(Admission::Rejected));
        b.release("a").unwrap();
        assert_eq!(b.acquire("b"), Ok(Admission::Active));
    }

    #[test]
    fn execute_runs_and_releases_even_on_failure() {
        let mut b = Bulkhead::new("payments", 1, 0).unwrap();
        assert_eq!(b.execute(|| Ok::<_, &str>(7)), Ok(Ok(7)));
        assert_eq!(b.execute(|| Err::<u8, _>("down")), Ok(Err("down")));
        assert_eq!(b.active_count(), 0);
    }

    #[test]
    fn execute_rejects_when_full_without_running() {
        let mut b = Bulkhead::new("payments", 1, 1).unwrap();
        b.acquire("slow").unwrap();
        let mut ran = false;
        let result = b.execute(|| {
            ran = true;
            Ok::<_, ()>(())
        });
        assert_eq!(
            result,
            Err(BulkheadError::Full {
                name: "payments".into()
            })
        );
        assert!(!ran);
        assert_eq!(b.rejected_count(), 1);
    }

    #[test]
    fn execute_ids_do_not_clash_with_caller_ids() {
        let mut b = Bulkhead::new("payments", 2, 0).unwrap();
        b.acquire("execute-1").unwrap();
        assert_eq!(b.execute(|| Ok::<_, ()>(1)), Ok(Ok(1)));
        assert_eq!(b.release("execute-1"), Ok(None));
    }

    #[test]
    fn registry_isolates_dependencies() {
        let mut r = BulkheadRegistry::new();
        r.register("payments", 1, 0).unwrap();
        r.register("catalog", 2, 0).unwrap();
        assert_eq!(
            r.register("catalog", 1, 0).unwrap_err(),
            BulkheadError::DuplicateName("catalog".into())
        );
        let payments = r.get_mut("payments").unwrap();
        payments.acquire("p1").unwrap();
        assert_eq!(payments.acquire("p2"), Ok(Admission::Rejected));
        let catalog = r.get_mut("catalog").unwrap();
        assert_eq!(catalog.acquire("c1"), Ok(Admission::Active));
        assert_eq!(r.names(), vec!["catalog".to_string(), "payments".into()]);
        assert!(matches!(
            r.get("shipping"),
            Err(BulkheadError::UnknownName(_))
        ));
        assert_eq!(Admission::Queued.to_string(), "queued");
    }
}
