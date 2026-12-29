//! The producer client in its four modes, and a retry loop driven by a
//! scripted list of network fates (so a worked example can say "the ack of
//! attempt 1 was lost" and show what each mode does about it).
//!
//! | Mode | Retries | Producer id | What a lost ack does |
//! |---|---|---|---|
//! | `AtMostOnce` | never | none | nothing; but a lost **request** is a lost message |
//! | `AtLeastOnce` | until acked | none | the retry is written again: a duplicate |
//! | `Idempotent` | until acked | fresh pid per instance, epoch 0 | the broker sees the same sequence and acknowledges the original offset |
//! | `Transactional` | until acked | pid per `transactional.id`, epoch bumped per instance | as idempotent, and a zombie instance is fenced |
//!
//! The sequence number is assigned once, when the batch is built
//! ([`Producer::batch`]), and the same batch is resent on every retry. That
//! is the whole trick: a retry is recognisable only because it carries the
//! same (pid, epoch, sequence) as the original.
//!
//! Author: Animesh Kumar Dubey

use crate::broker::{AppendError, Appended, Batch, Broker, Pid, ProducerMeta};
use crate::txn::{Coordinator, TxnError};
use std::collections::{BTreeMap, BTreeSet};

/// The producer's delivery guarantee.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    /// Send once, never retry.
    AtMostOnce,
    /// Retry until acknowledged, no deduplication.
    AtLeastOnce,
    /// Retry with a producer id and sequence numbers.
    Idempotent,
    /// Idempotent plus transactions and epoch fencing.
    Transactional,
}

impl Mode {
    /// The mode's name.
    pub fn as_str(&self) -> &'static str {
        match self {
            Mode::AtMostOnce => "at_most_once",
            Mode::AtLeastOnce => "at_least_once",
            Mode::Idempotent => "idempotent",
            Mode::Transactional => "transactional",
        }
    }

    /// Whether a timed-out send is retried.
    pub fn retries(&self) -> bool {
        *self != Mode::AtMostOnce
    }
}

/// Why a send failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SendError {
    /// The partition refused the batch.
    Append(AppendError),
    /// The coordinator refused (fenced, unknown).
    Txn(TxnError),
}

/// What the network does to one attempt.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Fate {
    /// Request and ack both arrive.
    Delivered,
    /// The request never reaches the broker.
    RequestLost,
    /// The broker writes (or deduplicates) the batch, the ack is lost.
    AckLost,
}

/// What [`Producer::deliver`] did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Delivery {
    /// Attempts made.
    pub attempts: u32,
    /// Times the broker actually wrote the batch.
    pub written: u32,
    /// Times the broker recognised a retry and did not write it.
    pub deduplicated: u32,
    /// The acknowledged result, if an ack arrived.
    pub acked: Option<Appended>,
    /// The last error the broker or coordinator returned.
    pub error: Option<SendError>,
    /// One line per attempt.
    pub trace: Vec<String>,
}

/// A producer instance.
#[derive(Debug, Clone)]
pub struct Producer {
    /// Delivery mode.
    pub mode: Mode,
    /// Producer id (0 for a plain producer).
    pub pid: Pid,
    /// Epoch.
    pub epoch: u16,
    /// The transactional id, for `Transactional`.
    pub txn_id: Option<String>,
    next_seq: BTreeMap<(String, u32), u64>,
    added: BTreeSet<(String, u32)>,
    /// Set once the broker or coordinator says this instance is fenced.
    pub fenced: bool,
}

impl Producer {
    /// A plain producer (`AtMostOnce` or `AtLeastOnce`).
    pub fn plain(mode: Mode) -> Self {
        assert!(matches!(mode, Mode::AtMostOnce | Mode::AtLeastOnce));
        Producer {
            mode,
            pid: 0,
            epoch: 0,
            txn_id: None,
            next_seq: BTreeMap::new(),
            added: BTreeSet::new(),
            fenced: false,
        }
    }

    /// An idempotent producer: a fresh pid from the coordinator.
    pub fn idempotent(coord: &mut Coordinator) -> Self {
        let (pid, epoch) = coord.new_idempotent_pid();
        Producer {
            mode: Mode::Idempotent,
            pid,
            epoch,
            ..Producer::plain(Mode::AtLeastOnce)
        }
    }

    /// A transactional producer instance for `txn_id` (fences the previous
    /// instance and aborts its open transaction).
    pub fn transactional(coord: &mut Coordinator, broker: &mut Broker, txn_id: &str) -> Self {
        let (pid, epoch) = coord.init_producer_id(broker, txn_id);
        Producer {
            mode: Mode::Transactional,
            pid,
            epoch,
            txn_id: Some(txn_id.to_string()),
            ..Producer::plain(Mode::AtLeastOnce)
        }
    }

    /// Build a batch for one partition, assigning its sequence numbers.
    /// Resend the returned batch unchanged on a retry.
    pub fn batch(&mut self, topic: &str, partition: u32, records: Vec<(String, String)>) -> Batch {
        let producer = match self.mode {
            Mode::AtMostOnce | Mode::AtLeastOnce => None,
            Mode::Idempotent | Mode::Transactional => {
                let seq = self
                    .next_seq
                    .entry((topic.to_string(), partition))
                    .or_insert(0);
                let meta = ProducerMeta {
                    pid: self.pid,
                    epoch: self.epoch,
                    base_seq: *seq,
                };
                *seq += records.len() as u64;
                Some(meta)
            }
        };
        Batch {
            records,
            producer,
            transactional: self.mode == Mode::Transactional,
        }
    }

    /// Give a batch's sequence numbers back: only for the last batch built
    /// for the partition, and only when the broker refused every attempt.
    /// Without this the numbers would be a gap, and the partition would
    /// refuse every later batch as out of order.
    pub fn take_back(&mut self, topic: &str, partition: u32, batch: &Batch) {
        if let Some(meta) = batch.producer {
            self.next_seq
                .insert((topic.to_string(), partition), meta.base_seq);
        }
    }

    /// Send one attempt of `batch` (adding the partition to the open
    /// transaction first, for a transactional producer).
    pub fn send(
        &mut self,
        coord: &mut Coordinator,
        broker: &mut Broker,
        topic: &str,
        partition: u32,
        batch: &Batch,
        now_ms: u64,
    ) -> Result<Appended, SendError> {
        if self.fenced {
            return Err(SendError::Txn(TxnError::Fenced));
        }
        if self.mode == Mode::Transactional {
            let key = (topic.to_string(), partition);
            if !self.added.contains(&key) {
                let id = self.txn_id.clone().expect("transactional id");
                coord
                    .add_partitions(&id, self.pid, self.epoch, &[(topic, partition)], now_ms)
                    .map_err(|e| self.fail_txn(e))?;
                self.added.insert(key);
            }
        }
        broker.append(topic, partition, batch).map_err(|e| {
            if matches!(e, AppendError::Fenced { .. }) {
                self.fenced = true;
            }
            SendError::Append(e)
        })
    }

    fn fail_txn(&mut self, e: TxnError) -> SendError {
        if e == TxnError::Fenced {
            self.fenced = true;
        }
        SendError::Txn(e)
    }

    /// Stage consumer offsets in the open transaction.
    pub fn send_offsets(
        &mut self,
        coord: &mut Coordinator,
        broker: &mut Broker,
        group: &str,
        offsets: &[(&str, u32, u64)],
        now_ms: u64,
    ) -> Result<(), SendError> {
        let id = self.txn_id.clone().expect("transactional id");
        coord
            .add_offsets(&id, self.pid, self.epoch, group, now_ms)
            .and_then(|_| {
                coord.txn_offset_commit(broker, &id, self.pid, self.epoch, group, offsets)
            })
            .map_err(|e| self.fail_txn(e))
    }

    /// Commit (or abort) the open transaction.
    pub fn end(
        &mut self,
        coord: &mut Coordinator,
        broker: &mut Broker,
        commit: bool,
    ) -> Result<usize, SendError> {
        let id = self.txn_id.clone().expect("transactional id");
        let r = coord
            .end_txn(broker, &id, self.pid, self.epoch, commit)
            .map_err(|e| self.fail_txn(e));
        self.added.clear();
        r
    }

    /// Send `batch` once per fate until an ack arrives (or once only, for
    /// `AtMostOnce`), and report what the broker did.
    #[allow(clippy::too_many_arguments)]
    pub fn deliver(
        &mut self,
        coord: &mut Coordinator,
        broker: &mut Broker,
        topic: &str,
        partition: u32,
        batch: &Batch,
        fates: &[Fate],
        now_ms: u64,
    ) -> Delivery {
        let mut d = Delivery {
            attempts: 0,
            written: 0,
            deduplicated: 0,
            acked: None,
            error: None,
            trace: Vec::new(),
        };
        for fate in fates {
            if d.attempts > 0 && !self.mode.retries() {
                break;
            }
            d.attempts += 1;
            let n = d.attempts;
            if *fate == Fate::RequestLost {
                d.trace.push(format!("attempt {n}: request lost"));
                continue;
            }
            match self.send(coord, broker, topic, partition, batch, now_ms) {
                Ok(a) => {
                    let what = match a {
                        Appended::New(o) => {
                            d.written += 1;
                            format!("written at offset {o}")
                        }
                        Appended::Duplicate(o) => {
                            d.deduplicated += 1;
                            format!("duplicate of offset {o}, not written")
                        }
                    };
                    if *fate == Fate::AckLost {
                        d.trace.push(format!("attempt {n}: {what}; ack lost"));
                        continue;
                    }
                    d.trace.push(format!("attempt {n}: {what}; acked"));
                    d.acked = Some(a);
                    return d;
                }
                Err(e) => {
                    let fenced = self.fenced;
                    d.trace
                        .push(format!("attempt {n}: refused ({})", describe(&e)));
                    d.error = Some(e);
                    if fenced {
                        return d;
                    }
                }
            }
        }
        d
    }
}

/// A short description of a send error.
pub fn describe(e: &SendError) -> String {
    match e {
        SendError::Append(AppendError::Fenced { current }) => {
            format!("fenced: the partition knows epoch {current}")
        }
        SendError::Append(AppendError::OutOfOrder { expected, got }) => {
            format!("out of order: expected sequence {expected}, got {got}")
        }
        SendError::Append(a) => a.as_str().to_string(),
        SendError::Txn(TxnError::Fenced) => "fenced by the coordinator".to_string(),
        SendError::Txn(TxnError::Unknown) => "unknown transactional id".to_string(),
        SendError::Txn(TxnError::MarkerFailed(e)) => format!("marker failed: {}", e.as_str()),
        SendError::Txn(TxnError::Concurrent) => "previous transaction still completing".to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn setup() -> (Broker, Coordinator) {
        let mut b = Broker::new();
        b.create_topic("t", 1, true);
        (b, Coordinator::default())
    }

    fn rec(k: &str) -> Vec<(String, String)> {
        vec![(k.to_string(), "100".to_string())]
    }

    #[test]
    fn a_lost_ack_duplicates_without_an_id_and_not_with_one() {
        let fates = [Fate::AckLost, Fate::Delivered];
        let (mut b, mut c) = setup();
        let mut p = Producer::plain(Mode::AtLeastOnce);
        let batch = p.batch("t", 0, rec("p-1"));
        let d = p.deliver(&mut c, &mut b, "t", 0, &batch, &fates, 0);
        assert_eq!((d.attempts, d.written), (2, 2));
        let (mut b, mut c) = setup();
        let mut p = Producer::idempotent(&mut c);
        let batch = p.batch("t", 0, rec("p-1"));
        let d = p.deliver(&mut c, &mut b, "t", 0, &batch, &fates, 0);
        assert_eq!((d.attempts, d.written, d.deduplicated), (2, 1, 1));
        assert_eq!(d.acked, Some(Appended::Duplicate(0)));
        assert_eq!(b.partition("t", 0).end(), 1);
    }

    #[test]
    fn at_most_once_loses_a_lost_request() {
        let (mut b, mut c) = setup();
        let mut p = Producer::plain(Mode::AtMostOnce);
        let batch = p.batch("t", 0, rec("p-1"));
        let d = p.deliver(
            &mut c,
            &mut b,
            "t",
            0,
            &batch,
            &[Fate::RequestLost, Fate::Delivered],
            0,
        );
        assert_eq!((d.attempts, d.written, d.acked), (1, 0, None));
    }

    #[test]
    fn sequence_numbers_advance_per_partition() {
        let mut c = Coordinator::default();
        let mut p = Producer::idempotent(&mut c);
        let a = p.batch(
            "t",
            0,
            vec![("a".into(), "1".into()), ("b".into(), "1".into())],
        );
        let b = p.batch("t", 0, rec("c"));
        let other = p.batch("t", 1, rec("d"));
        assert_eq!(a.producer.unwrap().base_seq, 0);
        assert_eq!(b.producer.unwrap().base_seq, 2);
        assert_eq!(other.producer.unwrap().base_seq, 0);
        assert_eq!(Mode::Transactional.as_str(), "transactional");
    }

    #[test]
    fn a_fenced_transactional_producer_stops() {
        let (mut b, mut c) = setup();
        let mut old = Producer::transactional(&mut c, &mut b, "x");
        let _new = Producer::transactional(&mut c, &mut b, "x");
        let batch = old.batch("t", 0, rec("p-1"));
        let d = old.deliver(&mut c, &mut b, "t", 0, &batch, &[Fate::Delivered; 3], 0);
        assert_eq!(d.attempts, 1);
        assert!(old.fenced);
        assert_eq!(d.error, Some(SendError::Txn(TxnError::Fenced)));
        assert_eq!(describe(&d.error.unwrap()), "fenced by the coordinator");
    }
}
