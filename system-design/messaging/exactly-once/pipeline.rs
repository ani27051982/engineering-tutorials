//! The payment-ledger service's core, with every dedupe layer in place and
//! one-shot fault switches to show each layer working:
//!
//! 1. **API idempotency key** (`Idempotency-Key` header, defaulting to the
//!    payment id): a repeated request gets the stored response; the same key
//!    with a different body is refused (`409`), and so is a payment id that
//!    comes back under a new key with another account or amount.
//! 2. **Idempotent producer**: the payment is appended to the `payments`
//!    topic (partition by account) with a producer id and sequence number;
//!    with `lose_ack` the first ack is lost and the retry is recognised by
//!    the broker.
//! 3. **Inbox**: the ledger sink for that partition reads `read_committed`,
//!    checks the inbox, charges the card and applies the payment with its
//!    inbox row in one local transaction. With `crash_before_commit` the
//!    sink "crashes" after the local commit and before the offset commit; on
//!    restart the payment is redelivered and the inbox recognises it.
//! 4. **Card idempotency key** (the payment id): with `card_timeout` the
//!    first response is lost and the retried call is answered from the key.
//!
//! The API is synchronous: a request returns after its payment is in the
//! ledger. Everything is in one process behind one mutex, which keeps the
//! lesson readable; [`crate::sim`] is where the stages run separately.
//!
//! **How long a payment is remembered.** The card API forgets a key 24 hours
//! after the charge. The payment's fingerprint and its inbox row live
//! exactly as long, on the same clock ([`Pipeline::advance_to`]). If the
//! inbox forgot first, a late copy would be credited while the card only
//! replays the old charge, and the ledger would be ahead of the card. That
//! is why the rows are dropped by age and never by count: with
//! [`PAYMENTS_KEPT`] payments younger than that, a new one is refused.
//!
//! Author: Animesh Kumar Dubey

use crate::broker::{partition_for, AppendError, Appended, Broker, Isolation, Kind};
use crate::external::{ApiResult, ExternalApi, DAY_MS};
use crate::group::ConsumerGroup;
use crate::ledger::{Inbox, LedgerDb, Payment};
use crate::producer::{Producer, SendError};
use crate::txn::Coordinator;
use std::collections::{BTreeMap, VecDeque};

/// The topic payments are written to.
pub const TOPIC: &str = "payments";
/// The ledger sink's consumer group.
pub const GROUP: &str = "ledger";
/// Payments remembered at once (fingerprint, charge id and inbox row), all
/// partitions together. When it is reached and none is 24 hours old, a new
/// payment is refused.
pub const PAYMENTS_KEPT: usize = 400_000;
/// API idempotency keys kept; the oldest are forgotten first. A repeat whose
/// key is forgotten goes on to the inbox, which stops it.
pub const API_KEYS_KEPT: usize = 100_000;

/// One-shot faults: each counter is the number of times the fault fires.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Faults {
    /// Lose the broker's ack of the next N produce requests.
    pub lose_ack: u32,
    /// Lose the card API's response to the next N charges.
    pub card_timeout: u32,
    /// Crash the sink after the local commit, before the offset commit, N times.
    pub crash_before_commit: u32,
}

/// Where a duplicate was caught.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Layer {
    /// The API's idempotency key.
    ApiKey,
    /// The broker's sequence numbers.
    BrokerSequence,
    /// The ledger's inbox.
    Inbox,
    /// The card API's idempotency key.
    CardKey,
}

impl Layer {
    /// Every layer, in pipeline order.
    pub const ALL: [Layer; 4] = [
        Layer::ApiKey,
        Layer::BrokerSequence,
        Layer::Inbox,
        Layer::CardKey,
    ];

    /// The metric label.
    pub fn as_str(&self) -> &'static str {
        match self {
            Layer::ApiKey => "api_key",
            Layer::BrokerSequence => "broker_sequence",
            Layer::Inbox => "inbox",
            Layer::CardKey => "card_key",
        }
    }
}

/// The answer to a payment request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    /// Applied now (`201`).
    Applied(Receipt),
    /// The same request was seen before: its stored answer (`200`).
    Replayed(Receipt),
    /// The key, or the payment id, was used for a different request (`409`).
    Conflict,
    /// The payment id is already in the ledger (sent under another key): not applied again (`200`).
    AlreadyApplied(Receipt),
    /// The broker refused the payment, or the service cannot remember one
    /// more (`503`).
    Unavailable(String),
}

/// What happened to one payment.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Receipt {
    /// Payment id.
    pub payment_id: String,
    /// Partition (and ledger shard).
    pub partition: u32,
    /// Offset in the `payments` topic.
    pub offset: u64,
    /// Produce attempts.
    pub attempts: u32,
    /// Account balance after the request, cents.
    pub balance_cents: i64,
    /// The card charge id.
    pub charge_id: String,
    /// Duplicates caught while handling this request, per layer.
    pub caught: Vec<(Layer, u32)>,
}

/// Running totals, for `/stats` and `/metrics`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Totals {
    /// Payments applied to the ledger.
    pub applied: u64,
    /// Produce requests sent (including retries).
    pub produce_requests: u64,
    /// Produce retries.
    pub producer_retries: u64,
    /// Duplicates caught, per layer.
    pub caught: BTreeMap<Layer, u64>,
    /// Sink crashes injected.
    pub sink_crashes: u64,
    /// Requests refused for a reused key or payment id.
    pub conflicts: u64,
}

/// What the service remembers about one payment id.
struct Known {
    /// `id|account|amount`.
    fingerprint: String,
    /// The card charge, once made.
    charge_id: Option<String>,
    /// The ledger shard that holds its inbox row.
    partition: u32,
}

/// The service state.
pub struct Pipeline {
    broker: Broker,
    coord: Coordinator,
    producer: Producer,
    ledger: LedgerDb,
    card: ExternalApi,
    group: ConsumerGroup,
    positions: Vec<u64>,
    api_keys: BTreeMap<String, (String, Receipt)>,
    api_key_order: VecDeque<String>,
    known: BTreeMap<String, Known>,
    known_order: VecDeque<(u64, String)>,
    payments_kept: usize,
    /// Produce requests each partition still refuses (no leader).
    no_leader: Vec<u32>,
    /// One-shot faults.
    pub faults: Faults,
    totals: Totals,
    partitions: u32,
    clock_ms: u64,
}

impl Pipeline {
    /// A pipeline with `partitions` partitions and `consumers` sink instances.
    pub fn new(partitions: u32, consumers: usize) -> Self {
        let mut broker = Broker::new();
        broker.create_topic(TOPIC, partitions, true);
        let mut coord = Coordinator::default();
        let producer = Producer::idempotent(&mut coord);
        let members: Vec<String> = (0..consumers.max(1)).map(|i| format!("sink-{i}")).collect();
        Pipeline {
            broker,
            coord,
            producer,
            ledger: LedgerDb::new(partitions, Inbox::unbounded),
            card: ExternalApi::new("ch"),
            group: ConsumerGroup::new(partitions, &members),
            positions: vec![0; partitions as usize],
            api_keys: BTreeMap::new(),
            api_key_order: VecDeque::new(),
            known: BTreeMap::new(),
            known_order: VecDeque::new(),
            payments_kept: PAYMENTS_KEPT,
            no_leader: vec![0; partitions as usize],
            faults: Faults::default(),
            totals: Totals::default(),
            partitions,
            clock_ms: 0,
        }
    }

    /// Partitions.
    pub fn partitions(&self) -> u32 {
        self.partitions
    }

    /// The broker (read-only).
    pub fn broker(&self) -> &Broker {
        &self.broker
    }

    /// The ledger (read-only).
    pub fn ledger(&self) -> &LedgerDb {
        &self.ledger
    }

    /// The card API (read-only).
    pub fn card(&self) -> &ExternalApi {
        &self.card
    }

    /// The sink group.
    pub fn group(&self) -> &ConsumerGroup {
        &self.group
    }

    /// API idempotency keys held.
    pub fn api_keys_held(&self) -> usize {
        self.api_keys.len()
    }

    /// Payments remembered (never more than [`PAYMENTS_KEPT`]).
    pub fn payments_remembered(&self) -> usize {
        self.known.len()
    }

    /// Move the pipeline's clock to `now_ms` (it never goes back). The
    /// service calls this with real time before each payment; without it no
    /// time passes and no key expires.
    pub fn advance_to(&mut self, now_ms: u64) {
        self.clock_ms = self.clock_ms.max(now_ms);
    }

    /// Running totals.
    pub fn totals(&self) -> &Totals {
        &self.totals
    }

    /// An account's balance and partition.
    pub fn balance(&self, account: &str) -> (i64, u32) {
        let p = partition_for(account, self.partitions);
        (self.ledger.shards[&p].balance(account), p)
    }

    /// The sink's committed offset for a partition.
    pub fn committed(&self, p: u32) -> u64 {
        self.broker.offsets.committed(GROUP, TOPIC, p)
    }

    fn catch(&mut self, layer: Layer, caught: &mut BTreeMap<Layer, u32>) {
        *self.totals.caught.entry(layer).or_insert(0) += 1;
        *caught.entry(layer).or_insert(0) += 1;
    }

    /// Handle one payment request under idempotency key `key`.
    pub fn pay(&mut self, key: &str, p: &Payment) -> Outcome {
        self.forget_old_payments();
        let mut caught = BTreeMap::new();
        let fingerprint = format!("{}|{}|{}", p.id, p.account, p.amount);
        if let Some((fp, receipt)) = self.api_keys.get(key).cloned() {
            if fp != fingerprint {
                self.totals.conflicts += 1;
                return Outcome::Conflict;
            }
            self.catch(Layer::ApiKey, &mut caught);
            // The stored answer, marked with what caught this repeat.
            return Outcome::Replayed(Receipt {
                caught: caught.into_iter().collect(),
                ..receipt
            });
        }
        // The inbox cannot see this one: another account usually means
        // another partition, whose inbox has never heard of the payment id.
        let is_new = match self.known.get(&p.id) {
            Some(k) if k.fingerprint != fingerprint => {
                self.totals.conflicts += 1;
                return Outcome::Conflict;
            }
            k => k.is_none(),
        };
        if is_new && self.known.len() >= self.payments_kept {
            return Outcome::Unavailable(format!(
                "{} payments in the last 24 h, no room to remember another",
                self.known.len()
            ));
        }
        let part = partition_for(&p.account, self.partitions);
        let batch = self
            .producer
            .batch(TOPIC, part, vec![(p.id.clone(), p.value())]);
        let mut attempts = 0;
        let mut written = false;
        let offset = loop {
            attempts += 1;
            self.totals.produce_requests += 1;
            if attempts > 1 {
                self.totals.producer_retries += 1;
            }
            let refuse = self.no_leader[part as usize] > 0;
            if refuse {
                self.no_leader[part as usize] -= 1;
                self.broker.partition_mut(TOPIC, part).set_available(false);
            }
            let r = self.producer.send(
                &mut self.coord,
                &mut self.broker,
                TOPIC,
                part,
                &batch,
                self.clock_ms,
            );
            if refuse {
                self.broker.partition_mut(TOPIC, part).set_available(true);
            }
            match r {
                Ok(a) => {
                    written = true;
                    if matches!(a, Appended::Duplicate(_)) {
                        self.catch(Layer::BrokerSequence, &mut caught);
                    }
                    if self.faults.lose_ack > 0 {
                        // The broker wrote it; the ack never reaches us.
                        self.faults.lose_ack -= 1;
                        continue;
                    }
                    break a.offset();
                }
                // Once it is written, giving up would answer "not taken"
                // for a payment that will be applied.
                Err(SendError::Append(AppendError::NotLeader)) if attempts < 3 || written => {}
                Err(e) => {
                    // Refused every time, so it is certainly not in the log.
                    self.producer.take_back(TOPIC, part, &batch);
                    return Outcome::Unavailable(crate::producer::describe(&e));
                }
            }
        };
        self.remember_payment(&p.id, &fingerprint, part);
        let already = self.ledger.shards[&part].inbox.contains(&p.id);
        self.consume(part, &mut caught);
        let Some(charge_id) = self.known.get(&p.id).and_then(|k| k.charge_id.clone()) else {
            // The card knows the id for another charge: nothing was credited.
            self.totals.conflicts += 1;
            return Outcome::Conflict;
        };
        let (balance, _) = self.balance(&p.account);
        let receipt = Receipt {
            payment_id: p.id.clone(),
            partition: part,
            offset,
            attempts,
            balance_cents: balance,
            charge_id,
            caught: caught.into_iter().collect(),
        };
        self.remember_key(key, fingerprint, receipt.clone());
        if already {
            Outcome::AlreadyApplied(receipt)
        } else {
            Outcome::Applied(receipt)
        }
    }

    fn remember_payment(&mut self, id: &str, fingerprint: &str, partition: u32) {
        if !self.known.contains_key(id) {
            self.known_order.push_back((self.clock_ms, id.to_string()));
            self.known.insert(
                id.to_string(),
                Known {
                    fingerprint: fingerprint.to_string(),
                    charge_id: None,
                    partition,
                },
            );
        }
    }

    /// Drop payments whose card key has expired: from then on the card would
    /// charge again, so the ledger must be willing to credit again.
    fn forget_old_payments(&mut self) {
        while let Some((at, _)) = self.known_order.front() {
            if self.clock_ms - at < DAY_MS {
                break;
            }
            let (_, id) = self.known_order.pop_front().expect("non-empty");
            if let Some(k) = self.known.remove(&id) {
                self.ledger.shard(k.partition).inbox.forget(&id);
            }
        }
    }

    fn remember_key(&mut self, key: &str, fingerprint: String, r: Receipt) {
        if self
            .api_keys
            .insert(key.to_string(), (fingerprint, r))
            .is_none()
        {
            self.api_key_order.push_back(key.to_string());
        }
        while self.api_key_order.len() > API_KEYS_KEPT {
            let old = self.api_key_order.pop_front().expect("non-empty");
            self.api_keys.remove(&old);
        }
    }

    /// Run the sink for one partition until it has applied everything
    /// committed, with crash and card faults.
    fn consume(&mut self, part: u32, caught: &mut BTreeMap<Layer, u32>) {
        loop {
            let pos = self.positions[part as usize];
            let f = self
                .broker
                .fetch(TOPIC, part, pos, Isolation::ReadCommitted, 1_000);
            if f.next_offset == pos {
                return;
            }
            for r in &f.records {
                let Some(pay) = Payment::parse(&r.key, &r.value) else {
                    continue;
                };
                if self.ledger.shards[&part].inbox.contains(&pay.id) {
                    self.catch(Layer::Inbox, caught);
                    continue;
                }
                // The card call, retried with the same key until answered.
                let res = loop {
                    let res =
                        self.card
                            .call(Some(&pay.id), &pay.account, pay.amount, self.clock_ms);
                    if matches!(res, ApiResult::Replayed(_)) {
                        self.catch(Layer::CardKey, caught);
                    }
                    if self.faults.card_timeout > 0 {
                        self.faults.card_timeout -= 1;
                        continue;
                    }
                    break res;
                };
                // Refused: no charge was made for this payment, so none of
                // it may reach the ledger.
                let Some(charge_id) = res.effect_id() else {
                    continue;
                };
                if let Some(k) = self.known.get_mut(&pay.id) {
                    k.charge_id = Some(charge_id.to_string());
                }
                let shard = self.ledger.shard(part);
                let mut t = shard.begin();
                t.credit(&pay.account, pay.amount);
                t.remember(&pay.id, r.offset);
                self.totals.applied += u64::from(shard.commit(t));
            }
            if self.faults.crash_before_commit > 0 {
                // Crash: the local transactions are committed, the offset
                // is not. The restarted sink reads from the committed offset.
                self.faults.crash_before_commit -= 1;
                self.totals.sink_crashes += 1;
                self.positions[part as usize] = self.committed(part);
                continue;
            }
            self.positions[part as usize] = f.next_offset;
            self.broker
                .offsets
                .commit(GROUP, TOPIC, part, f.next_offset);
        }
    }

    /// Leader failover on a partition (the new leader rebuilds the producer
    /// table from its log). Returns records lost (0 with `acks=all`).
    pub fn fail_over(&mut self, p: u32) -> u64 {
        self.broker.partition_mut(TOPIC, p).fail_over(true)
    }

    /// [`Pipeline::fail_over`], and the election takes a while: the
    /// partition refuses the next `requests` produce requests.
    pub fn fail_over_slowly(&mut self, p: u32, requests: u32) -> u64 {
        self.no_leader[p as usize] = requests;
        self.fail_over(p)
    }

    /// Write a payment in a transaction and abort it: visible to
    /// `read_uncommitted`, never to `read_committed` (so never applied).
    pub fn aborted_txn(&mut self, p: &Payment) -> (u32, u64) {
        let part = partition_for(&p.account, self.partitions);
        let mut tx = Producer::transactional(&mut self.coord, &mut self.broker, "admin-demo");
        let batch = tx.batch(TOPIC, part, vec![(p.id.clone(), p.value())]);
        let off = tx
            .send(
                &mut self.coord,
                &mut self.broker,
                TOPIC,
                part,
                &batch,
                self.clock_ms,
            )
            .map(|a| a.offset())
            .unwrap_or(0);
        let _ = tx.end(&mut self.coord, &mut self.broker, false);
        let mut none = BTreeMap::new();
        self.consume(part, &mut none);
        (part, off)
    }

    /// Change the number of sink instances; the inbox shards move with
    /// their partitions. Returns (partition, from, to) per move.
    pub fn rebalance(&mut self, consumers: usize) -> Vec<(u32, String, String)> {
        let members: Vec<String> = (0..consumers.max(1)).map(|i| format!("sink-{i}")).collect();
        self.group
            .rebalance(&members)
            .into_iter()
            .map(|m| {
                (
                    m.partition,
                    m.from.unwrap_or_default(),
                    m.to.unwrap_or_default(),
                )
            })
            .collect()
    }

    /// Records of one partition from `from`, at most `max`, with markers
    /// shown when reading uncommitted.
    pub fn log(&self, p: u32, iso: Isolation, from: u64, max: usize) -> Vec<crate::broker::Record> {
        let part = self.broker.partition(TOPIC, p);
        match iso {
            Isolation::ReadCommitted => part.fetch(from, iso, max).records,
            Isolation::ReadUncommitted => part
                .log()
                .iter()
                .skip(from as usize)
                .take(max)
                .cloned()
                .collect(),
        }
    }

    /// Open transactions on all partitions.
    pub fn open_transactions(&self) -> u64 {
        (0..self.partitions)
            .map(|p| {
                self.broker
                    .partition(TOPIC, p)
                    .producers()
                    .values()
                    .filter(|e| e.open_txn.is_some())
                    .count() as u64
            })
            .sum()
    }

    /// Whether a record is a marker.
    pub fn is_marker(k: Kind) -> bool {
        k != Kind::Data
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pay(id: &str, account: &str, amount: i64) -> Payment {
        Payment {
            id: id.into(),
            account: account.into(),
            amount,
        }
    }

    fn receipt(o: &Outcome) -> &Receipt {
        match o {
            Outcome::Applied(r) | Outcome::Replayed(r) | Outcome::AlreadyApplied(r) => r,
            other => panic!("{other:?}"),
        }
    }

    #[test]
    fn every_layer_catches_its_duplicate() {
        let mut pl = Pipeline::new(4, 2);
        let p1 = pay("p-1", "acct-1", 500);
        assert!(matches!(pl.pay("p-1", &p1), Outcome::Applied(_)));
        // Same request again: the API key.
        let r = pl.pay("p-1", &p1);
        assert!(matches!(r, Outcome::Replayed(_)));
        // Same key, different body.
        assert_eq!(pl.pay("p-1", &pay("p-1", "acct-1", 900)), Outcome::Conflict);
        // Same payment under a new key: produced again, the inbox stops it.
        let r = pl.pay("other-key", &p1);
        assert!(matches!(r, Outcome::AlreadyApplied(_)));
        assert_eq!(receipt(&r).caught, vec![(Layer::Inbox, 1)]);
        // Lost ack: the broker's sequence numbers.
        pl.faults.lose_ack = 1;
        let r = pl.pay("p-2", &pay("p-2", "acct-2", 300));
        assert_eq!(receipt(&r).attempts, 2);
        assert_eq!(receipt(&r).caught, vec![(Layer::BrokerSequence, 1)]);
        // Lost card response: the card key.
        pl.faults.card_timeout = 1;
        let r = pl.pay("p-3", &pay("p-3", "acct-3", 200));
        assert_eq!(receipt(&r).caught, vec![(Layer::CardKey, 1)]);
        // Crash before the offset commit: the inbox.
        pl.faults.crash_before_commit = 1;
        let r = pl.pay("p-4", &pay("p-4", "acct-4", 100));
        assert_eq!(receipt(&r).caught, vec![(Layer::Inbox, 1)]);
        assert_eq!(pl.ledger().total(), 1_100);
        assert_eq!(pl.card().total(), 1_100);
        assert_eq!(pl.card().effects().len(), 4);
        assert_eq!(pl.totals().applied, 4);
        assert_eq!(pl.balance("acct-1").0, 500);
    }

    #[test]
    fn a_payment_the_card_refuses_is_not_credited() {
        let mut pl = Pipeline::new(4, 2);
        // The card has the id from elsewhere, for another charge.
        pl.card.call(Some("p-1"), "acct-9", 1, 0);
        let p = pay("p-1", "acct-1", 500);
        assert_eq!(pl.pay("p-1", &p), Outcome::Conflict);
        assert_eq!((pl.ledger().total(), pl.card().total()), (0, 1));
        assert_eq!(pl.totals().applied, 0);
    }

    #[test]
    fn a_slow_election_refuses_and_then_goes_on() {
        let mut pl = Pipeline::new(1, 1);
        pl.pay("p-1", &pay("p-1", "acct-1", 1));
        // Two refused requests: the producer's retries bridge them.
        pl.fail_over_slowly(0, 2);
        let r = pl.pay("p-2", &pay("p-2", "acct-1", 1));
        assert_eq!(receipt(&r).attempts, 3);
        // Three: the payment is refused, and nothing of it stays behind.
        pl.fail_over_slowly(0, 3);
        let p3 = pay("p-3", "acct-1", 1);
        assert!(matches!(pl.pay("p-3", &p3), Outcome::Unavailable(_)));
        assert_eq!((pl.ledger().total(), pl.payments_remembered()), (2, 2));
        // The leader is back: the retry, and every later payment, goes through.
        assert!(matches!(pl.pay("p-3", &p3), Outcome::Applied(_)));
        assert!(matches!(
            pl.pay("p-4", &pay("p-4", "acct-1", 1)),
            Outcome::Applied(_)
        ));
        assert_eq!((pl.ledger().total(), pl.card().total()), (4, 4));
    }

    #[test]
    fn a_payment_is_remembered_exactly_as_long_as_the_card_key() {
        let mut pl = Pipeline::new(4, 2);
        pl.advance_to(1_000);
        let p1 = pay("p-1", "acct-1", 500);
        pl.pay("k-1", &p1);
        pl.advance_to(1_000 + DAY_MS - 1);
        assert!(matches!(pl.pay("k-2", &p1), Outcome::AlreadyApplied(_)));
        pl.advance_to(1_000 + DAY_MS);
        pl.advance_to(5); // the clock never goes back
        let r = pl.pay("k-3", &p1);
        assert!(matches!(r, Outcome::Applied(_)), "a new payment by now");
        assert_eq!(receipt(&r).charge_id, "ch_2");
        assert_eq!((pl.ledger().total(), pl.card().total()), (1_000, 1_000));
        assert_eq!((pl.payments_remembered(), pl.ledger().inbox_rows()), (1, 1));
    }

    #[test]
    fn a_full_memory_refuses_instead_of_forgetting() {
        let mut pl = Pipeline::new(2, 1);
        pl.payments_kept = 2;
        let p1 = pay("p-1", "acct-1", 1);
        pl.pay("p-1", &p1);
        pl.pay("p-2", &pay("p-2", "acct-2", 1));
        let p3 = pay("p-3", "acct-3", 1);
        assert!(matches!(pl.pay("p-3", &p3), Outcome::Unavailable(_)));
        // What is remembered is still answered, under any key.
        assert!(matches!(pl.pay("k-2", &p1), Outcome::AlreadyApplied(_)));
        pl.advance_to(DAY_MS);
        assert!(matches!(pl.pay("p-3", &p3), Outcome::Applied(_)));
        assert_eq!((pl.ledger().total(), pl.card().total()), (3, 3));
    }

    #[test]
    fn aborted_payments_are_never_applied() {
        let mut pl = Pipeline::new(2, 1);
        let (part, off) = pl.aborted_txn(&pay("p-x", "acct-9", 777));
        assert_eq!(pl.balance("acct-9").0, 0);
        let ru = pl.log(part, Isolation::ReadUncommitted, 0, 10);
        assert_eq!(ru.len(), 2, "data + abort marker");
        assert!(Pipeline::is_marker(ru[1].kind));
        assert!(pl.log(part, Isolation::ReadCommitted, 0, 10).is_empty());
        assert_eq!(off, 0);
        // A later payment on the same partition still flows.
        assert!(matches!(
            pl.pay("p-y", &pay("p-y", "acct-9", 5)),
            Outcome::Applied(_)
        ));
        assert_eq!(pl.balance("acct-9").0, 5);
        assert_eq!(pl.open_transactions(), 0);
    }

    #[test]
    fn failover_keeps_dedupe_and_rebalance_moves_partitions() {
        let mut pl = Pipeline::new(4, 2);
        pl.pay("p-1", &pay("p-1", "acct-1", 1));
        let (_, part) = pl.balance("acct-1");
        assert_eq!(pl.fail_over(part), 0);
        pl.faults.lose_ack = 1;
        let r = pl.pay("p-2", &pay("p-2", "acct-1", 1));
        assert_eq!(receipt(&r).caught, vec![(Layer::BrokerSequence, 1)]);
        let moves = pl.rebalance(1);
        assert_eq!(moves.len(), 2);
        assert_eq!(pl.group().owner(3), Some("sink-0"));
        assert_eq!(pl.committed(part), 2);
        assert_eq!(Layer::ALL.len(), 4);
    }
}
