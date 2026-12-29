//! A partitioned log broker with the pieces exactly-once processing needs:
//! producer ids, epochs and sequence numbers per partition, transaction
//! markers, the last stable offset, `read_committed` and
//! `read_uncommitted` fetches, consumer group offsets (also written inside a
//! transaction), replication with a high watermark, and leader failover.
//!
//! The model follows Kafka's design closely enough to show the same effects,
//! but it is a teaching model, not a reimplementation:
//!
//! * A **topic** is a list of **partitions**; a partition is an append-only
//!   `Vec<Record>`. A record's offset is its index.
//! * A producer with an id (`pid`) sends each batch with its **epoch** and a
//!   **base sequence** number per partition. The partition remembers, per
//!   pid, the epoch and the next sequence it expects. A batch whose
//!   sequence was already written is a **duplicate** (a retry after a lost
//!   ack): it is acknowledged with the original offset and not written
//!   again. A batch that skips ahead is **out of order** (an earlier batch
//!   was lost) and is refused so the producer resends in order. A batch from
//!   an older epoch is **fenced**: a newer instance of the same producer has
//!   taken over, so this one is a zombie.
//! * A transactional batch opens a transaction for its pid on the
//!   partition. The transaction coordinator ([`crate::txn`]) ends it by
//!   writing a **commit or abort marker** (a control record). The **last
//!   stable offset** (LSO) is the first offset of the oldest open
//!   transaction: a `read_committed` fetch stops there and skips records of
//!   aborted transactions; a `read_uncommitted` fetch reads up to the high
//!   watermark and returns aborted records too.
//! * **Replication**: records below the high watermark are on every
//!   in-sync replica. With `acks=all` the watermark moves with every append;
//!   with `acks=1` it lags, and a failover loses the unreplicated tail.
//!   On failover the new leader rebuilds the producer table from its log
//!   (the step that keeps deduplication working across a leader change).
//!
//! Author: Animesh Kumar Dubey

use crate::rng::hash_str;
use std::collections::{BTreeMap, VecDeque};

/// A producer id, assigned by the transaction coordinator. 0 means "no
/// id" (a plain producer without deduplication).
pub type Pid = u64;

/// What kind of record this is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    /// An application record.
    Data,
    /// A transaction commit marker (control record).
    Commit,
    /// A transaction abort marker (control record).
    Abort,
}

/// One record in a partition.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Record {
    /// Position in the partition.
    pub offset: u64,
    /// The message id (a payment id in this lesson), also the partition key.
    pub key: String,
    /// The payload.
    pub value: String,
    /// Producer id (0 for a plain producer).
    pub pid: Pid,
    /// Producer epoch.
    pub epoch: u16,
    /// Sequence number of this record (base sequence + index in the batch).
    pub seq: Option<u64>,
    /// Base sequence of the batch it came in, so that a new leader can tell
    /// from the log where each batch began.
    pub batch_seq: Option<u64>,
    /// Written inside a transaction.
    pub transactional: bool,
    /// Data or a marker.
    pub kind: Kind,
}

/// The producer fields of a batch.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ProducerMeta {
    /// Producer id.
    pub pid: Pid,
    /// Producer epoch.
    pub epoch: u16,
    /// Sequence number of the batch's first record.
    pub base_seq: u64,
}

/// A batch of records for one partition.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Batch {
    /// (key, value) pairs.
    pub records: Vec<(String, String)>,
    /// `None` for a plain producer (no deduplication).
    pub producer: Option<ProducerMeta>,
    /// Part of a transaction.
    pub transactional: bool,
}

/// A successful append.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Appended {
    /// Written at this base offset.
    New(u64),
    /// Already written (a retry); this is the original base offset.
    Duplicate(u64),
}

impl Appended {
    /// The base offset either way.
    pub fn offset(&self) -> u64 {
        match self {
            Appended::New(o) | Appended::Duplicate(o) => *o,
        }
    }
}

/// Why an append was refused.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AppendError {
    /// The batch's epoch is older than the partition's: a newer instance of
    /// this producer exists, so this one is a zombie.
    Fenced {
        /// The epoch the partition knows.
        current: u16,
    },
    /// The batch skips sequence numbers: an earlier batch has not arrived.
    OutOfOrder {
        /// The sequence the partition expects next.
        expected: u64,
        /// The batch's base sequence.
        got: u64,
    },
    /// A duplicate too old to be found in the recent-batch window, so its
    /// original offset is unknown.
    StaleSequence,
    /// The partition has no leader at the moment (failover in progress).
    NotLeader,
}

impl AppendError {
    /// A short name for logs and metrics.
    pub fn as_str(&self) -> &'static str {
        match self {
            AppendError::Fenced { .. } => "fenced",
            AppendError::OutOfOrder { .. } => "out_of_order",
            AppendError::StaleSequence => "stale_sequence",
            AppendError::NotLeader => "not_leader",
        }
    }
}

/// `read_committed` or `read_uncommitted`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Isolation {
    /// See every replicated record, including open and aborted transactions.
    ReadUncommitted,
    /// See records up to the last stable offset, without aborted ones.
    ReadCommitted,
}

impl Isolation {
    /// `read_committed` or `read_uncommitted`.
    pub fn as_str(&self) -> &'static str {
        match self {
            Isolation::ReadUncommitted => "read_uncommitted",
            Isolation::ReadCommitted => "read_committed",
        }
    }

    /// Parse the name.
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "read_uncommitted" => Some(Isolation::ReadUncommitted),
            "read_committed" => Some(Isolation::ReadCommitted),
            _ => None,
        }
    }
}

/// Batches remembered per producer for deduplication (Kafka keeps 5, the
/// most a producer may have in flight with idempotence on).
pub const DEDUPE_BATCHES: usize = 5;

/// What a partition remembers about one producer id.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProducerEntry {
    /// The newest epoch seen.
    pub epoch: u16,
    /// The sequence number expected next.
    pub next_seq: u64,
    /// The last [`DEDUPE_BATCHES`] batches: (base sequence, base offset).
    pub recent: VecDeque<(u64, u64)>,
    /// First offset of this producer's open transaction on the partition.
    pub open_txn: Option<u64>,
}

/// An aborted transaction's range on a partition (a `read_committed`
/// fetch skips the pid's data records in it).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AbortedTxn {
    /// Producer id.
    pub pid: Pid,
    /// First offset of the transaction.
    pub first: u64,
    /// Offset of the abort marker.
    pub last: u64,
}

/// One partition.
#[derive(Debug, Clone, Default)]
pub struct Partition {
    log: Vec<Record>,
    hw: u64,
    acks_all: bool,
    producers: BTreeMap<Pid, ProducerEntry>,
    aborted: Vec<AbortedTxn>,
    unavailable: bool,
}

/// What [`Partition::fetch`] returns.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Fetched {
    /// Data records, in offset order.
    pub records: Vec<Record>,
    /// Where the next fetch should start.
    pub next_offset: u64,
}

impl Partition {
    /// An empty partition. `acks_all`: every append is replicated before it
    /// is acknowledged (the high watermark follows the log end).
    pub fn new(acks_all: bool) -> Self {
        Partition {
            acks_all,
            ..Partition::default()
        }
    }

    /// Every record, markers included.
    pub fn log(&self) -> &[Record] {
        &self.log
    }

    /// The offset the next record will get.
    pub fn end(&self) -> u64 {
        self.log.len() as u64
    }

    /// The high watermark: records below it are replicated.
    pub fn high_watermark(&self) -> u64 {
        self.hw
    }

    /// The last stable offset: the first offset of the oldest open
    /// transaction, or the high watermark when none is open.
    pub fn last_stable_offset(&self) -> u64 {
        self.producers
            .values()
            .filter_map(|p| p.open_txn)
            .min()
            .map_or(self.hw, |o| o.min(self.hw))
    }

    /// The producer table.
    pub fn producers(&self) -> &BTreeMap<Pid, ProducerEntry> {
        &self.producers
    }

    /// Aborted transactions on this partition.
    pub fn aborted(&self) -> &[AbortedTxn] {
        &self.aborted
    }

    /// Whether the partition has a leader.
    pub fn is_available(&self) -> bool {
        !self.unavailable
    }

    /// Take the leader away (`false`) or give it back (`true`).
    pub fn set_available(&mut self, on: bool) {
        self.unavailable = !on;
    }

    /// Mark every record up to `offset` as replicated (only matters with
    /// `acks=1`; with `acks=all` the watermark follows the log end). A batch
    /// is replicated whole or not at all: an offset inside one counts only
    /// up to where that batch begins, or a failover would keep half a batch
    /// and take its retry for a duplicate.
    pub fn replicate_to(&mut self, offset: u64) {
        let mut to = offset.min(self.end());
        while let Some(r) = self.log.get(to as usize) {
            if r.seq == r.batch_seq {
                break; // the first record of a batch, or one without a sequence
            }
            to -= 1;
        }
        self.hw = to.max(self.hw);
    }

    fn push(&mut self, mut r: Record) -> u64 {
        let off = self.end();
        r.offset = off;
        self.log.push(r);
        if self.acks_all {
            self.hw = self.end();
        }
        off
    }

    /// Append a batch: deduplicate, check order and fence zombies when the
    /// batch carries producer fields.
    pub fn append(&mut self, batch: &Batch) -> Result<Appended, AppendError> {
        if self.unavailable {
            return Err(AppendError::NotLeader);
        }
        let n = batch.records.len() as u64;
        let Some(meta) = batch.producer else {
            let base = self.end();
            for (k, v) in &batch.records {
                self.push(Record {
                    offset: 0,
                    key: k.clone(),
                    value: v.clone(),
                    pid: 0,
                    epoch: 0,
                    seq: None,
                    batch_seq: None,
                    transactional: false,
                    kind: Kind::Data,
                });
            }
            return Ok(Appended::New(base));
        };
        let entry = self
            .producers
            .entry(meta.pid)
            .or_insert_with(|| ProducerEntry {
                epoch: meta.epoch,
                next_seq: 0,
                recent: VecDeque::new(),
                open_txn: None,
            });
        if meta.epoch < entry.epoch {
            return Err(AppendError::Fenced {
                current: entry.epoch,
            });
        }
        if meta.epoch > entry.epoch {
            // A new epoch starts its sequence numbers again at 0.
            entry.epoch = meta.epoch;
            entry.next_seq = 0;
            entry.recent.clear();
        }
        if meta.base_seq < entry.next_seq {
            return match entry.recent.iter().find(|(s, _)| *s == meta.base_seq) {
                Some(&(_, off)) => Ok(Appended::Duplicate(off)),
                None => Err(AppendError::StaleSequence),
            };
        }
        if meta.base_seq > entry.next_seq {
            return Err(AppendError::OutOfOrder {
                expected: entry.next_seq,
                got: meta.base_seq,
            });
        }
        entry.next_seq += n;
        let base = self.end();
        let entry = self.producers.get_mut(&meta.pid).expect("just inserted");
        entry.recent.push_back((meta.base_seq, base));
        if entry.recent.len() > DEDUPE_BATCHES {
            entry.recent.pop_front();
        }
        if batch.transactional && entry.open_txn.is_none() {
            entry.open_txn = Some(base);
        }
        for (i, (k, v)) in batch.records.iter().enumerate() {
            self.push(Record {
                offset: 0,
                key: k.clone(),
                value: v.clone(),
                pid: meta.pid,
                epoch: meta.epoch,
                seq: Some(meta.base_seq + i as u64),
                batch_seq: Some(meta.base_seq),
                transactional: batch.transactional,
                kind: Kind::Data,
            });
        }
        Ok(Appended::New(base))
    }

    /// Write a commit or abort marker for `pid`'s transaction (the
    /// coordinator's second phase). The marker's epoch becomes the
    /// partition's epoch for the pid, so a zombie's later batches are
    /// fenced. The marker is written even when no data of the transaction
    /// arrived here: a batch may still be on its way, and only a record in
    /// the log tells the next leader that its epoch is over. Returns the
    /// marker's offset.
    pub fn write_marker(&mut self, pid: Pid, epoch: u16, commit: bool) -> Result<u64, AppendError> {
        if self.unavailable {
            return Err(AppendError::NotLeader);
        }
        let entry = self.producers.entry(pid).or_insert_with(|| ProducerEntry {
            epoch,
            next_seq: 0,
            recent: VecDeque::new(),
            open_txn: None,
        });
        if epoch < entry.epoch {
            return Err(AppendError::Fenced {
                current: entry.epoch,
            });
        }
        if epoch > entry.epoch {
            entry.epoch = epoch;
            entry.next_seq = 0;
            entry.recent.clear();
        }
        let first = entry.open_txn.take();
        let off = self.push(Record {
            offset: 0,
            key: String::new(),
            value: if commit { "COMMIT" } else { "ABORT" }.to_string(),
            pid,
            epoch,
            seq: None,
            batch_seq: None,
            transactional: true,
            kind: if commit { Kind::Commit } else { Kind::Abort },
        });
        if let (false, Some(first)) = (commit, first) {
            self.aborted.push(AbortedTxn {
                pid,
                first,
                last: off,
            });
        }
        Ok(off)
    }

    fn is_aborted(&self, r: &Record) -> bool {
        r.transactional
            && self
                .aborted
                .iter()
                .any(|a| a.pid == r.pid && a.first <= r.offset && r.offset <= a.last)
    }

    /// Read data records from `from`, at most `max`, with the given
    /// isolation. Markers are never returned.
    pub fn fetch(&self, from: u64, isolation: Isolation, max: usize) -> Fetched {
        let upper = match isolation {
            Isolation::ReadUncommitted => self.hw,
            Isolation::ReadCommitted => self.last_stable_offset(),
        };
        let mut records = Vec::new();
        let mut next = from;
        while next < upper && records.len() < max {
            let r = &self.log[next as usize];
            next += 1;
            if r.kind != Kind::Data {
                continue;
            }
            if isolation == Isolation::ReadCommitted && self.is_aborted(r) {
                continue;
            }
            records.push(r.clone());
        }
        Fetched {
            records,
            next_offset: next.max(from),
        }
    }

    /// Leader failover: the new leader has only the replicated prefix (the
    /// tail above the high watermark is lost) and, when `rebuild_state` is
    /// set, rebuilds the producer table and the open and aborted
    /// transactions from that log. With `rebuild_state` off it starts with
    /// an empty producer table, the bug that lets a retried batch in twice
    /// (see `regression_new_leader_forgets_producer_sequences`).
    pub fn fail_over(&mut self, rebuild_state: bool) -> u64 {
        let lost = self.end() - self.hw;
        self.log.truncate(self.hw as usize);
        self.producers.clear();
        self.aborted.clear();
        if rebuild_state {
            let log = std::mem::take(&mut self.log);
            for r in &log {
                if r.pid == 0 {
                    continue;
                }
                let e = self
                    .producers
                    .entry(r.pid)
                    .or_insert_with(|| ProducerEntry {
                        epoch: r.epoch,
                        next_seq: 0,
                        recent: VecDeque::new(),
                        open_txn: None,
                    });
                if r.epoch > e.epoch {
                    e.epoch = r.epoch;
                    e.next_seq = 0;
                    e.recent.clear();
                }
                match r.kind {
                    Kind::Data => {
                        let seq = r.seq.unwrap_or(0);
                        // One entry per batch, as the old leader had it.
                        if r.batch_seq == Some(seq) {
                            e.recent.push_back((seq, r.offset));
                            if e.recent.len() > DEDUPE_BATCHES {
                                e.recent.pop_front();
                            }
                        }
                        e.next_seq = seq + 1;
                        if r.transactional && e.open_txn.is_none() {
                            e.open_txn = Some(r.offset);
                        }
                    }
                    Kind::Commit | Kind::Abort => {
                        if let Some(first) = e.open_txn.take() {
                            if r.kind == Kind::Abort {
                                self.aborted.push(AbortedTxn {
                                    pid: r.pid,
                                    first,
                                    last: r.offset,
                                });
                            }
                        }
                    }
                }
            }
            self.log = log;
        }
        lost
    }
}

/// Committed consumer-group offsets, plus offsets written inside open
/// transactions (they become committed with the commit marker, or vanish
/// with the abort marker).
#[derive(Debug, Clone, Default)]
pub struct OffsetStore {
    committed: BTreeMap<GroupPartition, u64>,
    pending: BTreeMap<Pid, Vec<(GroupPartition, u64)>>,
}

/// (group, topic, partition).
type GroupPartition = (String, String, u32);

impl OffsetStore {
    /// Commit `offset` (the next offset to read) for a group's partition.
    pub fn commit(&mut self, group: &str, topic: &str, partition: u32, offset: u64) {
        self.committed
            .insert((group.into(), topic.into(), partition), offset);
    }

    /// The committed offset (0 when none).
    pub fn committed(&self, group: &str, topic: &str, partition: u32) -> u64 {
        *self
            .committed
            .get(&(group.to_string(), topic.to_string(), partition))
            .unwrap_or(&0)
    }

    /// Stage an offset inside `pid`'s transaction.
    pub fn stage(&mut self, pid: Pid, group: &str, topic: &str, partition: u32, offset: u64) {
        self.pending
            .entry(pid)
            .or_default()
            .push(((group.into(), topic.into(), partition), offset));
    }

    /// Finish `pid`'s staged offsets: commit them or drop them.
    pub fn complete(&mut self, pid: Pid, commit: bool) -> usize {
        let staged = self.pending.remove(&pid).unwrap_or_default();
        let n = staged.len();
        if commit {
            for (k, v) in staged {
                self.committed.insert(k, v);
            }
        }
        n
    }
}

/// The broker: topics of partitions and the group offsets.
#[derive(Debug, Clone, Default)]
pub struct Broker {
    topics: BTreeMap<String, Vec<Partition>>,
    /// Consumer group offsets.
    pub offsets: OffsetStore,
}

/// The partition a key goes to: a stable hash of the key, mod the count.
pub fn partition_for(key: &str, partitions: u32) -> u32 {
    (hash_str(key) % partitions.max(1) as u64) as u32
}

impl Broker {
    /// A broker with no topics.
    pub fn new() -> Self {
        Broker::default()
    }

    /// Create a topic (`acks_all` for every partition).
    pub fn create_topic(&mut self, name: &str, partitions: u32, acks_all: bool) {
        self.topics.insert(
            name.to_string(),
            (0..partitions).map(|_| Partition::new(acks_all)).collect(),
        );
    }

    /// Partitions of a topic.
    pub fn partition_count(&self, topic: &str) -> u32 {
        self.topics.get(topic).map_or(0, |p| p.len() as u32)
    }

    /// One partition.
    pub fn partition(&self, topic: &str, p: u32) -> &Partition {
        &self.topics[topic][p as usize]
    }

    /// One partition, mutable.
    pub fn partition_mut(&mut self, topic: &str, p: u32) -> &mut Partition {
        &mut self
            .topics
            .get_mut(topic)
            .unwrap_or_else(|| panic!("no topic {topic}"))[p as usize]
    }

    /// Append a batch to one partition.
    pub fn append(&mut self, topic: &str, p: u32, batch: &Batch) -> Result<Appended, AppendError> {
        self.partition_mut(topic, p).append(batch)
    }

    /// Fetch from one partition.
    pub fn fetch(&self, topic: &str, p: u32, from: u64, iso: Isolation, max: usize) -> Fetched {
        self.partition(topic, p).fetch(from, iso, max)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn batch(keys: &[&str], meta: Option<(Pid, u16, u64)>, txn: bool) -> Batch {
        Batch {
            records: keys.iter().map(|k| (k.to_string(), "v".into())).collect(),
            producer: meta.map(|(pid, epoch, base_seq)| ProducerMeta {
                pid,
                epoch,
                base_seq,
            }),
            transactional: txn,
        }
    }

    #[test]
    fn plain_producer_writes_every_retry() {
        let mut p = Partition::new(true);
        let b = batch(&["p-1"], None, false);
        assert_eq!(p.append(&b), Ok(Appended::New(0)));
        assert_eq!(
            p.append(&b),
            Ok(Appended::New(1)),
            "no dedupe without a pid"
        );
        assert_eq!(p.end(), 2);
    }

    #[test]
    fn sequences_dedupe_and_order() {
        let mut p = Partition::new(true);
        assert_eq!(
            p.append(&batch(&["a", "b"], Some((7, 0, 0)), false)),
            Ok(Appended::New(0))
        );
        // Retry of the same batch: acknowledged with the original offset.
        assert_eq!(
            p.append(&batch(&["a", "b"], Some((7, 0, 0)), false)),
            Ok(Appended::Duplicate(0))
        );
        // A gap: batch 4.. before batch 2.. arrived.
        assert_eq!(
            p.append(&batch(&["e"], Some((7, 0, 4)), false)),
            Err(AppendError::OutOfOrder {
                expected: 2,
                got: 4
            })
        );
        assert_eq!(
            p.append(&batch(&["c", "d"], Some((7, 0, 2)), false)),
            Ok(Appended::New(2))
        );
        assert_eq!(
            p.append(&batch(&["e"], Some((7, 0, 4)), false)),
            Ok(Appended::New(4))
        );
        assert_eq!(p.end(), 5);
        assert_eq!(p.producers()[&7].next_seq, 5);
    }

    #[test]
    fn old_epoch_is_fenced_and_new_epoch_restarts_sequences() {
        let mut p = Partition::new(true);
        p.append(&batch(&["a"], Some((3, 0, 0)), false)).unwrap();
        assert_eq!(
            p.append(&batch(&["b"], Some((3, 1, 0)), false)),
            Ok(Appended::New(1))
        );
        assert_eq!(
            p.append(&batch(&["c"], Some((3, 0, 1)), false)),
            Err(AppendError::Fenced { current: 1 })
        );
    }

    #[test]
    fn duplicates_older_than_the_window_are_refused() {
        let mut p = Partition::new(true);
        for s in 0..(DEDUPE_BATCHES as u64 + 2) {
            p.append(&batch(&["x"], Some((1, 0, s)), false)).unwrap();
        }
        assert_eq!(
            p.append(&batch(&["x"], Some((1, 0, 0)), false)),
            Err(AppendError::StaleSequence)
        );
    }

    #[test]
    fn read_committed_stops_at_the_lso_and_skips_aborted() {
        let mut p = Partition::new(true);
        p.append(&batch(&["plain"], None, false)).unwrap(); // 0
        p.append(&batch(&["t1"], Some((5, 0, 0)), true)).unwrap(); // 1, open
        p.append(&batch(&["plain2"], None, false)).unwrap(); // 2
        assert_eq!(p.last_stable_offset(), 1);
        let rc = p.fetch(0, Isolation::ReadCommitted, 10);
        assert_eq!(rc.records.len(), 1);
        assert_eq!(rc.next_offset, 1);
        let ru = p.fetch(0, Isolation::ReadUncommitted, 10);
        assert_eq!(ru.records.len(), 3);
        assert_eq!(p.write_marker(5, 0, false), Ok(3)); // abort
        assert_eq!(p.last_stable_offset(), 4);
        let rc = p.fetch(0, Isolation::ReadCommitted, 10);
        let keys: Vec<&str> = rc.records.iter().map(|r| r.key.as_str()).collect();
        assert_eq!(keys, ["plain", "plain2"]);
        assert_eq!(rc.next_offset, 4);
        let ru = p.fetch(0, Isolation::ReadUncommitted, 10);
        assert_eq!(ru.records.len(), 3, "aborted data still visible");
        assert_eq!(p.write_marker(5, 0, true), Ok(4), "a marker without data");
        assert_eq!((p.last_stable_offset(), p.aborted().len()), (5, 1));
    }

    #[test]
    fn marker_with_a_new_epoch_fences_the_old_one() {
        let mut p = Partition::new(true);
        p.append(&batch(&["a"], Some((9, 0, 0)), true)).unwrap();
        p.write_marker(9, 1, false).unwrap();
        assert_eq!(
            p.append(&batch(&["b"], Some((9, 0, 1)), true)),
            Err(AppendError::Fenced { current: 1 })
        );
    }

    #[test]
    fn failover_keeps_the_replicated_prefix_and_rebuilds_state() {
        let mut p = Partition::new(false); // acks=1
        p.append(&batch(&["a"], Some((2, 0, 0)), false)).unwrap();
        p.append(&batch(&["b"], Some((2, 0, 1)), false)).unwrap();
        p.replicate_to(1);
        p.append(&batch(&["c"], Some((2, 0, 2)), true)).unwrap();
        assert_eq!(p.fail_over(true), 2, "two unreplicated records lost");
        assert_eq!(p.end(), 1);
        assert_eq!(p.producers()[&2].next_seq, 1);
        // The retry of seq 0 is still recognised after the rebuild.
        assert_eq!(
            p.append(&batch(&["a"], Some((2, 0, 0)), false)),
            Ok(Appended::Duplicate(0))
        );
        let mut q = Partition::new(true);
        q.append(&batch(&["t"], Some((4, 0, 0)), true)).unwrap();
        q.fail_over(true);
        assert_eq!(q.last_stable_offset(), 0, "open transaction rebuilt");
        q.set_available(false);
        assert_eq!(
            q.append(&batch(&["x"], None, false)),
            Err(AppendError::NotLeader)
        );
    }

    #[test]
    fn half_a_replicated_batch_counts_as_none() {
        let mut p = Partition::new(false); // acks=1
        p.append(&batch(&["a"], Some((2, 0, 0)), false)).unwrap();
        let b = batch(&["b", "c", "d"], Some((2, 0, 1)), false);
        p.append(&b).unwrap();
        p.replicate_to(2);
        assert_eq!(p.high_watermark(), 1);
        p.fail_over(true);
        assert_eq!(p.append(&b), Ok(Appended::New(1)), "written whole");
        assert_eq!(p.end(), 4);
        p.replicate_to(4);
        assert_eq!(p.high_watermark(), 4);
    }

    #[test]
    fn group_offsets_inside_a_transaction() {
        let mut s = OffsetStore::default();
        s.commit("g", "t", 0, 5);
        s.stage(1, "g", "t", 0, 9);
        assert_eq!(s.committed("g", "t", 0), 5);
        assert_eq!(s.complete(1, false), 1);
        assert_eq!(s.committed("g", "t", 0), 5);
        s.stage(1, "g", "t", 0, 9);
        s.complete(1, true);
        assert_eq!(s.committed("g", "t", 0), 9);
        assert_eq!(partition_for("p-1", 4), partition_for("p-1", 4));
        let mut b = Broker::new();
        b.create_topic("x", 3, true);
        assert_eq!(b.partition_count("x"), 3);
        b.append("x", 2, &batch(&["k"], None, false)).unwrap();
        assert_eq!(
            b.fetch("x", 2, 0, Isolation::ReadCommitted, 5)
                .records
                .len(),
            1
        );
    }
}
