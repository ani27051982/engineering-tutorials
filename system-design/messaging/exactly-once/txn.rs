//! The transaction coordinator: producer ids and epochs per
//! `transactional.id`, and the two-phase commit that makes a set of writes
//! to several partitions, plus the consumer offsets of the input, visible
//! all at once or not at all.
//!
//! One transaction of a read-process-write loop:
//!
//! 1. `init_producer_id(txn_id)` once per producer instance: returns the
//!    pid and a **bumped epoch**. If the previous instance left a
//!    transaction open, it is aborted now (abort markers written with the
//!    new epoch), and every later request from the previous instance is
//!    fenced. This is how a zombie (an instance that was cut off by a
//!    network partition and still thinks it is alive) is stopped.
//! 2. `add_partitions` before the first write to a partition, and
//!    `add_offsets` before writing consumer offsets: the coordinator records
//!    which partitions it will have to write markers to.
//! 3. The producer writes its batches (transactional, so the partitions
//!    hold them as an open transaction) and stages the input offsets with
//!    `txn_offset_commit`.
//! 4. `end_txn(commit)`: phase one writes `PrepareCommit` to the
//!    coordinator's own log (the decision is durable from here); phase two
//!    writes a commit marker to every partition in the transaction and
//!    commits the staged offsets; then `CompleteCommit`. A coordinator that
//!    crashes between the two phases finishes phase two when it recovers
//!    ([`Coordinator::recover`]), so a prepared transaction always
//!    completes the same way.
//!
//! A transaction left open longer than the timeout is aborted by
//! [`Coordinator::expire`], so a dead producer cannot hold back the last
//! stable offset (and every `read_committed` consumer) forever.
//!
//! Author: Animesh Kumar Dubey

use crate::broker::{AppendError, Broker, Pid};
use std::collections::{BTreeMap, BTreeSet};

/// A transaction's state in the coordinator's log.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TxnState {
    /// No transaction open.
    Empty,
    /// Partitions or offsets added, not yet ended.
    Ongoing,
    /// Commit decided (logged), markers not all written.
    PrepareCommit,
    /// Abort decided (logged), markers not all written.
    PrepareAbort,
    /// Committed.
    CompleteCommit,
    /// Aborted.
    CompleteAbort,
}

impl TxnState {
    /// The state's name.
    pub fn as_str(&self) -> &'static str {
        match self {
            TxnState::Empty => "Empty",
            TxnState::Ongoing => "Ongoing",
            TxnState::PrepareCommit => "PrepareCommit",
            TxnState::PrepareAbort => "PrepareAbort",
            TxnState::CompleteCommit => "CompleteCommit",
            TxnState::CompleteAbort => "CompleteAbort",
        }
    }
}

/// What the coordinator keeps per `transactional.id`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TxnMeta {
    /// Producer id (stable across instances of the same transactional id).
    pub pid: Pid,
    /// Current epoch (bumped by every `init_producer_id`).
    pub epoch: u16,
    /// State.
    pub state: TxnState,
    /// (topic, partition) pairs written in the open transaction.
    pub partitions: BTreeSet<(String, u32)>,
    /// Consumer groups whose offsets are in the transaction.
    pub groups: BTreeSet<String>,
    /// When the open transaction started (virtual ms).
    pub started_ms: u64,
    /// The used-up producer id whose last transaction still needs its
    /// markers (set only when `init_producer_id` moved on to a new pid).
    closing: Option<(Pid, u16)>,
}

/// Why a coordinator call was refused.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TxnError {
    /// The caller's epoch is old: a newer instance exists.
    Fenced,
    /// Unknown transactional id.
    Unknown,
    /// A marker could not be written (the partition has no leader). The
    /// outcome is already decided and logged; the coordinator keeps
    /// retrying the markers ([`Coordinator::retry_markers`]).
    MarkerFailed(AppendError),
    /// The previous transaction's markers are still being written; retry.
    Concurrent,
}

/// The epoch that only fences: no producer instance ever gets it. When the
/// epochs below it are used up, the transactional id gets a new pid.
const LAST_EPOCH: u16 = u16::MAX;

/// The coordinator.
#[derive(Debug, Clone)]
pub struct Coordinator {
    txns: BTreeMap<String, TxnMeta>,
    next_pid: Pid,
    /// The coordinator's log, one line per state change (for traces).
    pub log: Vec<String>,
    /// Transactions open longer than this are aborted by [`Coordinator::expire`].
    pub timeout_ms: u64,
    /// Requests served (`init`, `add_partitions`, `add_offsets`,
    /// `txn_offset_commit`, `end_txn`), for the cost of transactions.
    pub requests: u64,
    /// Markers written.
    pub markers: u64,
}

impl Default for Coordinator {
    fn default() -> Self {
        Coordinator::new(60_000)
    }
}

impl Coordinator {
    /// A coordinator with this transaction timeout.
    pub fn new(timeout_ms: u64) -> Self {
        Coordinator {
            txns: BTreeMap::new(),
            next_pid: 1000,
            log: Vec::new(),
            timeout_ms,
            requests: 0,
            markers: 0,
        }
    }

    /// The metadata of a transactional id.
    pub fn meta(&self, txn_id: &str) -> Option<&TxnMeta> {
        self.txns.get(txn_id)
    }

    /// A producer id for a producer that is idempotent but not
    /// transactional: a fresh pid, epoch 0, every time (so a restarted
    /// instance cannot be deduplicated against its previous life).
    pub fn new_idempotent_pid(&mut self) -> (Pid, u16) {
        self.requests += 1;
        self.next_pid += 1;
        (self.next_pid, 0)
    }

    /// Register an instance of `txn_id`: same pid, epoch + 1 (a new pid and
    /// epoch 0 once the epochs are used up). An open transaction of the
    /// previous instance is aborted first.
    pub fn init_producer_id(&mut self, broker: &mut Broker, txn_id: &str) -> (Pid, u16) {
        self.requests += 1;
        if !self.txns.contains_key(txn_id) {
            self.next_pid += 1;
            let meta = TxnMeta {
                pid: self.next_pid,
                epoch: 0,
                state: TxnState::Empty,
                partitions: BTreeSet::new(),
                groups: BTreeSet::new(),
                started_ms: 0,
                closing: None,
            };
            self.log.push(format!(
                "{txn_id}: InitProducerId -> pid {} epoch 0",
                meta.pid
            ));
            self.txns.insert(txn_id.to_string(), meta);
            return (self.next_pid, 0);
        }
        // Finish a prepared transaction first (its outcome is decided).
        let _ = self.finish(broker, txn_id);
        let meta = self.txns.get_mut(txn_id).expect("present");
        let was_open = meta.state == TxnState::Ongoing;
        let old = (meta.pid, meta.epoch);
        meta.epoch = meta.epoch.saturating_add(1);
        if meta.epoch == LAST_EPOCH {
            // Going on would wrap to 0 and fence the new instance instead of
            // the old one. The markers of what is open still carry the old
            // pid, with the last epoch, which fences every instance it had.
            if was_open || matches!(meta.state, TxnState::PrepareCommit | TxnState::PrepareAbort) {
                meta.closing.get_or_insert((meta.pid, LAST_EPOCH));
            }
            self.next_pid += 1;
            (meta.pid, meta.epoch) = (self.next_pid, 0);
        }
        let (pid, epoch) = (meta.pid, meta.epoch);
        self.log.push(format!(
            "{txn_id}: InitProducerId -> pid {pid} epoch {epoch} (fences {}epoch {})",
            if old.0 == pid {
                String::new()
            } else {
                format!("pid {} ", old.0)
            },
            old.1
        ));
        if was_open {
            let meta = self.txns.get_mut(txn_id).expect("present");
            meta.state = TxnState::PrepareAbort;
            self.log.push(format!(
                "{txn_id}: PrepareAbort (previous instance's transaction)"
            ));
            let _ = self.finish(broker, txn_id);
        }
        (pid, epoch)
    }

    fn check(&mut self, txn_id: &str, pid: Pid, epoch: u16) -> Result<&mut TxnMeta, TxnError> {
        let meta = self.txns.get_mut(txn_id).ok_or(TxnError::Unknown)?;
        if meta.pid != pid || meta.epoch != epoch {
            return Err(TxnError::Fenced);
        }
        Ok(meta)
    }

    fn open(meta: &mut TxnMeta, now_ms: u64) -> Result<(), TxnError> {
        match meta.state {
            TxnState::Ongoing => Ok(()),
            TxnState::PrepareCommit | TxnState::PrepareAbort => Err(TxnError::Concurrent),
            _ => {
                meta.state = TxnState::Ongoing;
                meta.started_ms = now_ms;
                Ok(())
            }
        }
    }

    /// Add partitions to the open transaction (starting one if needed).
    pub fn add_partitions(
        &mut self,
        txn_id: &str,
        pid: Pid,
        epoch: u16,
        parts: &[(&str, u32)],
        now_ms: u64,
    ) -> Result<(), TxnError> {
        self.requests += 1;
        let meta = self.check(txn_id, pid, epoch)?;
        Self::open(meta, now_ms)?;
        for (t, p) in parts {
            meta.partitions.insert((t.to_string(), *p));
        }
        Ok(())
    }

    /// Add a consumer group's offsets to the open transaction.
    pub fn add_offsets(
        &mut self,
        txn_id: &str,
        pid: Pid,
        epoch: u16,
        group: &str,
        now_ms: u64,
    ) -> Result<(), TxnError> {
        self.requests += 1;
        let meta = self.check(txn_id, pid, epoch)?;
        Self::open(meta, now_ms)?;
        meta.groups.insert(group.to_string());
        Ok(())
    }

    /// Stage consumer offsets in the transaction (they commit with it).
    #[allow(clippy::too_many_arguments)]
    pub fn txn_offset_commit(
        &mut self,
        broker: &mut Broker,
        txn_id: &str,
        pid: Pid,
        epoch: u16,
        group: &str,
        offsets: &[(&str, u32, u64)],
    ) -> Result<(), TxnError> {
        self.requests += 1;
        let meta = self.check(txn_id, pid, epoch)?;
        if matches!(meta.state, TxnState::PrepareCommit | TxnState::PrepareAbort) {
            return Err(TxnError::Concurrent);
        }
        if !meta.groups.contains(group) {
            meta.groups.insert(group.to_string());
        }
        for (t, p, o) in offsets {
            broker.offsets.stage(pid, group, t, *p, *o);
        }
        Ok(())
    }

    /// End the transaction: phase one (log the decision), phase two
    /// (markers and offsets), complete. Returns the markers written.
    pub fn end_txn(
        &mut self,
        broker: &mut Broker,
        txn_id: &str,
        pid: Pid,
        epoch: u16,
        commit: bool,
    ) -> Result<usize, TxnError> {
        self.prepare(txn_id, pid, epoch, commit)?;
        self.finish(broker, txn_id)
    }

    /// Phase one only: log `PrepareCommit` or `PrepareAbort`. After this
    /// the outcome is decided even if the coordinator crashes.
    pub fn prepare(
        &mut self,
        txn_id: &str,
        pid: Pid,
        epoch: u16,
        commit: bool,
    ) -> Result<(), TxnError> {
        self.requests += 1;
        let meta = self.check(txn_id, pid, epoch)?;
        if meta.state != TxnState::Ongoing {
            return Ok(());
        }
        meta.state = if commit {
            TxnState::PrepareCommit
        } else {
            TxnState::PrepareAbort
        };
        let parts: Vec<String> = meta
            .partitions
            .iter()
            .map(|(t, p)| format!("{t}-{p}"))
            .collect();
        self.log.push(format!(
            "{txn_id}: {} pid {pid} epoch {epoch} [{}]",
            if commit {
                "PrepareCommit"
            } else {
                "PrepareAbort"
            },
            parts.join(", ")
        ));
        Ok(())
    }

    /// Phase two for a prepared transaction: write the markers (with the
    /// current epoch) and finish the staged offsets. A no-op otherwise. A
    /// partition without a leader does not hold up the others: each marker
    /// is written once, and a later call writes only the missing ones.
    fn finish(&mut self, broker: &mut Broker, txn_id: &str) -> Result<usize, TxnError> {
        let meta = self.txns.get_mut(txn_id).ok_or(TxnError::Unknown)?;
        let commit = match meta.state {
            TxnState::PrepareCommit => true,
            TxnState::PrepareAbort => false,
            _ => return Ok(0),
        };
        let (pid, epoch) = meta.closing.unwrap_or((meta.pid, meta.epoch));
        // The offsets do not wait for a partition without a leader: a new
        // instance reads them as soon as it has its epoch, and from the old
        // ones it would process the decided transaction's input again.
        broker.offsets.complete(pid, commit);
        let mut written = 0;
        let mut failed = None;
        meta.partitions.retain(|(t, p)| {
            match broker.partition_mut(t, *p).write_marker(pid, epoch, commit) {
                Ok(_) => {
                    written += 1;
                    false
                }
                Err(e) => {
                    failed = Some(e);
                    true
                }
            }
        });
        self.markers += written as u64;
        if let Some(e) = failed {
            return Err(TxnError::MarkerFailed(e));
        }
        let meta = self.txns.get_mut(txn_id).expect("present");
        meta.state = if commit {
            TxnState::CompleteCommit
        } else {
            TxnState::CompleteAbort
        };
        meta.closing = None;
        meta.groups.clear();
        self.log.push(format!(
            "{txn_id}: {} ({written} markers)",
            meta.state.as_str()
        ));
        Ok(written)
    }

    fn prepared(&self) -> Vec<String> {
        self.txns
            .iter()
            .filter(|(_, m)| matches!(m.state, TxnState::PrepareCommit | TxnState::PrepareAbort))
            .map(|(k, _)| k.clone())
            .collect()
    }

    /// After a coordinator restart: finish every prepared transaction the
    /// way it was decided. Returns how many were finished.
    pub fn recover(&mut self, broker: &mut Broker) -> usize {
        let mut done = 0;
        for id in self.prepared() {
            self.log
                .push(format!("{id}: recovery finishes the prepared transaction"));
            done += usize::from(self.finish(broker, &id).is_ok());
        }
        done
    }

    /// The coordinator's background job: try again to write the markers of
    /// transactions whose outcome is decided but whose markers failed (a
    /// partition without a leader). Returns how many completed.
    pub fn retry_markers(&mut self, broker: &mut Broker) -> usize {
        let mut done = 0;
        for id in self.prepared() {
            done += usize::from(self.finish(broker, &id).is_ok());
        }
        done
    }

    /// Abort every transaction open for longer than the timeout (bumping
    /// the epoch so the stuck producer is fenced). Returns the ids aborted.
    pub fn expire(&mut self, broker: &mut Broker, now_ms: u64) -> Vec<String> {
        let stale: Vec<String> = self
            .txns
            .iter()
            .filter(|(_, m)| {
                m.state == TxnState::Ongoing
                    && now_ms.saturating_sub(m.started_ms) > self.timeout_ms
            })
            .map(|(k, _)| k.clone())
            .collect();
        for id in &stale {
            let meta = self.txns.get_mut(id).expect("present");
            // At most LAST_EPOCH: no instance has that one.
            meta.epoch = meta.epoch.saturating_add(1);
            meta.state = TxnState::PrepareAbort;
            self.log.push(format!(
                "{id}: timed out, PrepareAbort with epoch {}",
                meta.epoch
            ));
            let _ = self.finish(broker, id);
        }
        stale
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::broker::{Batch, Isolation, ProducerMeta};

    fn setup() -> (Broker, Coordinator) {
        let mut b = Broker::new();
        b.create_topic("out", 2, true);
        b.create_topic("in", 1, true);
        (b, Coordinator::new(1_000))
    }

    fn txn_batch(key: &str, pid: Pid, epoch: u16, seq: u64) -> Batch {
        Batch {
            records: vec![(key.into(), "v".into())],
            producer: Some(ProducerMeta {
                pid,
                epoch,
                base_seq: seq,
            }),
            transactional: true,
        }
    }

    #[test]
    fn commit_writes_markers_and_offsets_together() {
        let (mut b, mut c) = setup();
        let (pid, ep) = c.init_producer_id(&mut b, "proc");
        c.add_partitions("proc", pid, ep, &[("out", 0), ("out", 1)], 0)
            .unwrap();
        b.append("out", 0, &txn_batch("a", pid, ep, 0)).unwrap();
        b.append("out", 1, &txn_batch("b", pid, ep, 0)).unwrap();
        c.txn_offset_commit(&mut b, "proc", pid, ep, "g", &[("in", 0, 7)])
            .unwrap();
        assert_eq!(b.offsets.committed("g", "in", 0), 0);
        assert!(b
            .fetch("out", 0, 0, Isolation::ReadCommitted, 9)
            .records
            .is_empty());
        assert_eq!(c.end_txn(&mut b, "proc", pid, ep, true), Ok(2));
        assert_eq!(b.offsets.committed("g", "in", 0), 7);
        assert_eq!(
            b.fetch("out", 1, 0, Isolation::ReadCommitted, 9)
                .records
                .len(),
            1
        );
        assert_eq!(c.meta("proc").unwrap().state, TxnState::CompleteCommit);
    }

    #[test]
    fn a_new_instance_aborts_and_fences_the_old_one() {
        let (mut b, mut c) = setup();
        let (pid, e0) = c.init_producer_id(&mut b, "proc");
        c.add_partitions("proc", pid, e0, &[("out", 0)], 0).unwrap();
        b.append("out", 0, &txn_batch("z", pid, e0, 0)).unwrap();
        let (pid2, e1) = c.init_producer_id(&mut b, "proc");
        assert_eq!((pid2, e1), (pid, 1));
        // The zombie's open transaction was aborted.
        assert!(b
            .fetch("out", 0, 0, Isolation::ReadCommitted, 9)
            .records
            .is_empty());
        assert_eq!(b.partition("out", 0).aborted().len(), 1);
        // Every call from the old epoch is fenced, and so is its next write.
        assert_eq!(
            c.add_partitions("proc", pid, e0, &[("out", 1)], 0),
            Err(TxnError::Fenced)
        );
        assert_eq!(
            c.end_txn(&mut b, "proc", pid, e0, true),
            Err(TxnError::Fenced)
        );
        assert!(matches!(
            b.append("out", 0, &txn_batch("z2", pid, e0, 1)),
            Err(AppendError::Fenced { current: 1 })
        ));
    }

    #[test]
    fn used_up_epochs_give_a_new_pid_and_still_fence() {
        let (mut b, mut c) = setup();
        let (pid, _) = c.init_producer_id(&mut b, "proc");
        let mut last = (pid, 0);
        for _ in 1..LAST_EPOCH {
            last = c.init_producer_id(&mut b, "proc");
        }
        assert_eq!(last, (pid, LAST_EPOCH - 1));
        c.add_partitions("proc", pid, last.1, &[("out", 0), ("out", 1)], 0)
            .unwrap();
        b.append("out", 0, &txn_batch("z", pid, last.1, 0)).unwrap();
        // The abort markers cannot be written yet, so the old transaction
        // is still closing while the new pid is already given out.
        b.partition_mut("out", 0).set_available(false);
        let (new, epoch) = c.init_producer_id(&mut b, "proc");
        assert!(new != pid && epoch == 0);
        assert_eq!(
            c.add_partitions("proc", new, 0, &[("out", 0)], 1),
            Err(TxnError::Concurrent)
        );
        b.partition_mut("out", 0).set_available(true);
        assert_eq!(c.retry_markers(&mut b), 1);
        for p in 0..2 {
            assert_eq!(
                b.append("out", p, &txn_batch("z2", pid, last.1, 1)),
                Err(AppendError::Fenced {
                    current: LAST_EPOCH
                })
            );
        }
        // The next transaction closes under the new pid.
        c.add_partitions("proc", new, 0, &[("out", 0)], 2).unwrap();
        b.append("out", 0, &txn_batch("a", new, 0, 0)).unwrap();
        assert_eq!(c.end_txn(&mut b, "proc", new, 0, true), Ok(1));
        let r = b.fetch("out", 0, 0, Isolation::ReadCommitted, 9).records;
        assert_eq!(r.len(), 1);
        // A timeout may use the last epoch too.
        for _ in 1..LAST_EPOCH {
            last = c.init_producer_id(&mut b, "proc");
        }
        c.add_partitions("proc", new, last.1, &[("out", 0)], 0)
            .unwrap();
        assert_eq!(c.expire(&mut b, 5_000).len(), 1);
        assert_eq!(c.init_producer_id(&mut b, "proc").1, 0);
    }

    #[test]
    fn one_leaderless_partition_does_not_hold_up_the_other_markers() {
        let (mut b, mut c) = setup();
        let (pid, e0) = c.init_producer_id(&mut b, "p");
        c.add_partitions("p", pid, e0, &[("out", 0), ("out", 1)], 0)
            .unwrap();
        b.partition_mut("out", 0).set_available(false);
        c.init_producer_id(&mut b, "p");
        assert!(
            matches!(
                b.append("out", 1, &txn_batch("zombie", pid, e0, 0)),
                Err(AppendError::Fenced { current: 1 })
            ),
            "partition 1 has its marker although partition 0 has no leader"
        );
        b.partition_mut("out", 0).set_available(true);
        assert_eq!(c.retry_markers(&mut b), 1);
        assert_eq!((c.markers, b.partition("out", 1).end()), (2, 1));
    }

    #[test]
    fn a_new_instance_sees_the_offsets_of_a_decided_transaction() {
        let (mut b, mut c) = setup();
        let (pid, ep) = c.init_producer_id(&mut b, "p");
        c.add_partitions("p", pid, ep, &[("out", 0)], 0).unwrap();
        b.append("out", 0, &txn_batch("a", pid, ep, 0)).unwrap();
        c.txn_offset_commit(&mut b, "p", pid, ep, "g", &[("in", 0, 7)])
            .unwrap();
        // The commit is decided, but its marker has to wait for a leader.
        b.partition_mut("out", 0).set_available(false);
        assert!(c.end_txn(&mut b, "p", pid, ep, true).is_err());
        assert_eq!(
            c.txn_offset_commit(&mut b, "p", pid, ep, "g", &[("in", 0, 9)]),
            Err(TxnError::Concurrent)
        );
        // The process dies here. Its successor must not redo offsets 0 to 6.
        c.init_producer_id(&mut b, "p");
        assert_eq!(b.offsets.committed("g", "in", 0), 7);
        b.partition_mut("out", 0).set_available(true);
        assert_eq!(c.retry_markers(&mut b), 1);
        let r = b.fetch("out", 0, 0, Isolation::ReadCommitted, 9).records;
        assert_eq!((r.len(), b.offsets.committed("g", "in", 0)), (1, 7));
    }

    #[test]
    fn prepared_transactions_complete_after_a_crash() {
        let (mut b, mut c) = setup();
        let (pid, ep) = c.init_producer_id(&mut b, "p");
        c.add_partitions("p", pid, ep, &[("out", 0)], 0).unwrap();
        b.append("out", 0, &txn_batch("a", pid, ep, 0)).unwrap();
        c.prepare("p", pid, ep, true).unwrap();
        // Crash here: markers not written, data invisible to read_committed.
        assert_eq!(b.partition("out", 0).last_stable_offset(), 0);
        assert_eq!(c.recover(&mut b), 1);
        assert_eq!(
            b.fetch("out", 0, 0, Isolation::ReadCommitted, 9)
                .records
                .len(),
            1
        );
    }

    #[test]
    fn stuck_transactions_expire() {
        let (mut b, mut c) = setup();
        let (pid, ep) = c.init_producer_id(&mut b, "p");
        c.add_partitions("p", pid, ep, &[("out", 0)], 100).unwrap();
        b.append("out", 0, &txn_batch("a", pid, ep, 0)).unwrap();
        assert!(c.expire(&mut b, 1_000).is_empty());
        assert_eq!(c.expire(&mut b, 1_101), vec!["p".to_string()]);
        assert_eq!(b.partition("out", 0).last_stable_offset(), 2);
        assert_eq!(c.end_txn(&mut b, "p", pid, ep, true), Err(TxnError::Fenced));
        assert!(c.log.iter().any(|l| l.contains("timed out")));
        // Markers to a partition without a leader: decided, finished later.
        let (pid, ep) = c.init_producer_id(&mut b, "q");
        c.add_partitions("q", pid, ep, &[("out", 1)], 2_000)
            .unwrap();
        b.append("out", 1, &txn_batch("m", pid, ep, 0)).unwrap();
        b.partition_mut("out", 1).set_available(false);
        assert!(matches!(
            c.end_txn(&mut b, "q", pid, ep, true),
            Err(TxnError::MarkerFailed(AppendError::NotLeader))
        ));
        assert_eq!(
            c.add_partitions("q", pid, ep, &[("out", 0)], 2_001),
            Err(TxnError::Concurrent)
        );
        assert_eq!(c.retry_markers(&mut b), 0);
        b.partition_mut("out", 1).set_available(true);
        assert_eq!(c.retry_markers(&mut b), 1);
        assert_eq!(c.meta("q").unwrap().state, TxnState::CompleteCommit);
        let (p1, e1) = c.new_idempotent_pid();
        let (p2, _) = c.new_idempotent_pid();
        assert!(p1 != p2 && e1 == 0);
    }
}
