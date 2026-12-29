//! The `make load-test` simulation: a payment pipeline on a virtual clock,
//! run once per strategy under the same fault schedule.
//!
//! ```text
//! clients -> producer -> [payments, P partitions] -> processor -> [entries, P partitions] -> ledger sink -> ledger shards
//!                                                                                                       \-> card API
//! ```
//!
//! * **Source and producer.** Payments arrive as a Poisson stream (seeded),
//!   keyed by account, so one account's payments stay in one partition. A
//!   producer instance batches them per partition every `linger_ms` with at
//!   most `max_in_flight` batches in flight per partition. Each request can
//!   be lost, or its ack can be lost (seeded, per batch and attempt); a
//!   retry is sent after `request_timeout_ms`. A small share of payments is
//!   submitted a second time by the client (a client-side retry), which no
//!   broker mechanism can recognise because it is a new send.
//! * **Processor** (read-process-write): reads `payments`, writes one
//!   ledger entry per payment to `entries` (same partition), and commits its
//!   input offsets: before processing (at-most-once), after (at-least-once),
//!   or in the same transaction as its output (transactional).
//! * **Ledger sink:** a consumer group of `sink_instances` that reads
//!   `entries`, charges the card (an external API whose response can be
//!   lost, so the call is retried), and applies the payment to the
//!   partition's ledger shard in one local transaction, deduplicating by
//!   inbox, by stored offset, or not at all.
//!
//! The fault schedule, the same for every strategy: a zombie producer (cut
//! off by a network partition for 800 ms, replaced after 300 ms, then back),
//! a broker failover on one partition (200 ms without a leader, in-flight
//! acks lost), a processor crash, a sink crash after applying but before
//! committing, and a sink instance that pauses for longer than the session
//! timeout, which makes the group rebalance.
//!
//! Every time is a virtual millisecond, every random draw a hash of
//! (seed, message, attempt), so the results are exact and identical on
//! every machine.
//!
//! Author: Animesh Kumar Dubey

use crate::broker::{AppendError, Batch, Broker, Isolation};
use crate::external::ExternalApi;
use crate::group::{ConsumerGroup, StateLocation};
use crate::ledger::{Dedupe, Inbox, LedgerDb, Payment, INBOX_ENTRY_BYTES};
use crate::metrics::Histogram;
use crate::producer::{Mode, Producer, SendError};
use crate::rng::{mix, round_to, SplitMix64};
use crate::txn::{Coordinator, TxnError};
use std::collections::{BTreeMap, VecDeque};

const PAYMENTS: &str = "payments";
const ENTRIES: &str = "entries";
const PROC_GROUP: &str = "processor";
const SINK_GROUP: &str = "ledger";
const SOURCE_TXN: &str = "payments-producer";
const PROC_TXN: &str = "processor";

/// When the scheduled faults happen (virtual ms).
#[derive(Debug, Clone, PartialEq)]
pub struct Faults {
    /// Producer instance A is cut off from here for `zombie_ms`; B takes
    /// over `takeover_ms` later; A comes back after `zombie_ms`.
    pub zombie_at: Option<u64>,
    /// How long A is cut off.
    pub zombie_ms: u64,
    /// When B takes over (after the cut-off starts).
    pub takeover_ms: u64,
    /// (time, partition): the partition's leader fails over.
    pub failover_at: Option<(u64, u32)>,
    /// How long the partition has no leader.
    pub failover_ms: u64,
    /// The processor crashes (after writing a poll's output, before committing).
    pub processor_crash_at: Option<u64>,
    /// Sink instance 0 crashes (after applying, before committing offsets).
    pub sink_crash_at: Option<u64>,
    /// Sink instance 1 pauses (a long GC pause) for `pause_ms`.
    pub sink_pause_at: Option<u64>,
    /// How long the pause lasts.
    pub pause_ms: u64,
    /// The group's session timeout: a pause longer than this is a rebalance.
    pub session_ms: u64,
    /// How long a crashed process takes to restart.
    pub restart_ms: u64,
}

impl Faults {
    /// The standard schedule over a 10 s run.
    pub fn standard() -> Self {
        Faults {
            zombie_at: Some(1_500),
            zombie_ms: 800,
            takeover_ms: 300,
            failover_at: Some((3_000, 1)),
            failover_ms: 200,
            processor_crash_at: Some(4_530),
            sink_crash_at: Some(6_080),
            sink_pause_at: Some(7_590),
            pause_ms: 400,
            session_ms: 200,
            restart_ms: 300,
        }
    }

    /// No scheduled faults (random losses still apply).
    pub fn none() -> Self {
        Faults {
            zombie_at: None,
            failover_at: None,
            processor_crash_at: None,
            sink_crash_at: None,
            sink_pause_at: None,
            ..Faults::standard()
        }
    }
}

/// The modelled workload.
#[derive(Debug, Clone, PartialEq)]
pub struct Workload {
    /// Seed for arrivals, accounts and every network fate.
    pub seed: u64,
    /// Payments arrive during this long.
    pub duration_ms: u64,
    /// Then the pipeline runs on this long to finish.
    pub drain_ms: u64,
    /// Arrivals per second.
    pub rate_per_s: f64,
    /// Partitions of both topics (and ledger shards).
    pub partitions: u32,
    /// Accounts payments are spread over.
    pub accounts: u32,
    /// Share of payments to one hot account (0 for none).
    pub hot_share: f64,
    /// Share of payments the client submits twice.
    pub client_resubmit: f64,
    /// How much later the second submission comes.
    pub resubmit_after_ms: u64,
    /// Producer to broker round trip.
    pub rtt_ms: u64,
    /// A send without an ack is retried after this long.
    pub request_timeout_ms: u64,
    /// The producer batches for this long.
    pub linger_ms: u64,
    /// Batches in flight per partition (Kafka allows up to 5 with idempotence).
    pub max_in_flight: usize,
    /// Most records in one batch.
    pub max_batch: usize,
    /// Probability a produce request is lost.
    pub request_loss: f64,
    /// Probability a produce ack is lost.
    pub ack_loss: f64,
    /// Consumers poll this often.
    pub poll_ms: u64,
    /// Non-transactional stages commit offsets this often.
    pub commit_ms: u64,
    /// Transactional stages commit a transaction this often.
    pub txn_ms: u64,
    /// Ledger sink instances.
    pub sink_instances: usize,
    /// Sink cost per record (one local transaction), microseconds.
    pub apply_us: u64,
    /// Extra sink cost per record with an inbox (lookup + row).
    pub inbox_us: u64,
    /// Probability a card response is lost (the call is retried).
    pub card_loss: f64,
    /// The scheduled faults.
    pub faults: Faults,
}

/// The standard workload: 10 s of 2,000 payments/s over 4 partitions.
pub fn standard_workload() -> Workload {
    Workload {
        seed: 42,
        duration_ms: 10_000,
        drain_ms: 3_000,
        rate_per_s: 2_000.0,
        partitions: 4,
        accounts: 1_000,
        hot_share: 0.0,
        client_resubmit: 0.002,
        resubmit_after_ms: 500,
        rtt_ms: 2,
        request_timeout_ms: 30,
        linger_ms: 5,
        max_in_flight: 5,
        max_batch: 64,
        request_loss: 0.01,
        ack_loss: 0.02,
        poll_ms: 5,
        commit_ms: 100,
        txn_ms: 100,
        sink_instances: 2,
        apply_us: 200,
        inbox_us: 50,
        card_loss: 0.01,
        faults: Faults::standard(),
    }
}

/// How an offset-committing stage orders its commit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Commit {
    /// Commit the input offsets, then process (at-most-once).
    BeforeProcessing,
    /// Process, then commit every `commit_ms` (at-least-once).
    AfterProcessing,
    /// Output and input offsets in one transaction every `txn_ms`.
    Transactional,
}

/// One end-to-end strategy.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Strategy {
    /// Name in the tables.
    pub name: &'static str,
    /// Source producer mode.
    pub producer: Mode,
    /// Processor commit order.
    pub processor: Commit,
    /// The sink commits before applying (at-most-once) or after.
    pub sink_commit_first: bool,
    /// The sink's isolation level.
    pub sink_isolation: Isolation,
    /// The sink's dedupe.
    pub dedupe: Dedupe,
    /// Inbox bound per partition (`None`: unbounded).
    pub inbox_window: Option<usize>,
    /// Where the inbox lives.
    pub state: StateLocation,
    /// Idempotency keys on the card API.
    pub card_keys: bool,
}

impl Strategy {
    const BASE: Strategy = Strategy {
        name: "",
        producer: Mode::AtLeastOnce,
        processor: Commit::AfterProcessing,
        sink_commit_first: false,
        sink_isolation: Isolation::ReadUncommitted,
        dedupe: Dedupe::None,
        inbox_window: None,
        state: StateLocation::WithPartition,
        card_keys: false,
    };
}

/// The strategies compared in the load test, in table order.
pub fn standard_strategies() -> Vec<Strategy> {
    let b = Strategy::BASE;
    vec![
        Strategy {
            name: "at-most-once",
            producer: Mode::AtMostOnce,
            processor: Commit::BeforeProcessing,
            sink_commit_first: true,
            ..b.clone()
        },
        Strategy {
            name: "at-least-once",
            ..b.clone()
        },
        Strategy {
            name: "idempotent producer",
            producer: Mode::Idempotent,
            ..b.clone()
        },
        Strategy {
            name: "transactions, read_uncommitted sink",
            producer: Mode::Transactional,
            processor: Commit::Transactional,
            dedupe: Dedupe::OffsetWithOutput,
            ..b.clone()
        },
        Strategy {
            name: "transactions (Kafka-style EOS)",
            producer: Mode::Transactional,
            processor: Commit::Transactional,
            sink_isolation: Isolation::ReadCommitted,
            dedupe: Dedupe::OffsetWithOutput,
            ..b.clone()
        },
        Strategy {
            name: "at-least-once + inbox",
            dedupe: Dedupe::Inbox,
            ..b.clone()
        },
        Strategy {
            name: "inbox, window 256 per partition",
            dedupe: Dedupe::Inbox,
            inbox_window: Some(256),
            ..b.clone()
        },
        Strategy {
            name: "inbox not moved on rebalance",
            dedupe: Dedupe::Inbox,
            state: StateLocation::ConsumerLocal,
            ..b.clone()
        },
        end_to_end(),
    ]
}

/// The recommended combination: transactions in the log, an inbox at the
/// sink, idempotency keys at the card API.
pub fn end_to_end() -> Strategy {
    Strategy {
        name: "end to end: EOS + inbox + keys",
        producer: Mode::Transactional,
        processor: Commit::Transactional,
        sink_isolation: Isolation::ReadCommitted,
        dedupe: Dedupe::Inbox,
        card_keys: true,
        ..Strategy::BASE
    }
}

/// What one run measured.
#[derive(Debug, Clone, PartialEq)]
pub struct Report {
    /// Strategy name.
    pub name: String,
    /// Distinct payments submitted.
    pub payments: u64,
    /// Distinct payments in the ledger at the end: its entries without the
    /// extra ones (counted on its own, so that `applied + losses` checks
    /// the books).
    pub applied: u64,
    /// Payments never applied.
    pub losses: u64,
    /// Extra ledger applications (a payment applied twice counts 1).
    pub duplicates: u64,
    /// Extra card charges.
    pub double_charges: u64,
    /// Ledger total minus the sum of the distinct payments, cents.
    pub ledger_error_cents: i64,
    /// End-to-end latency (arrival to first ledger apply), microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Broker, coordinator, database and API operations per payment.
    pub ops_per_payment: f64,
    /// Produce requests that reached the broker.
    pub produce_requests: u64,
    /// Retries sent by producers.
    pub producer_retries: u64,
    /// Batches the broker recognised as retries.
    pub broker_deduplicated: u64,
    /// Producer instances fenced.
    pub fenced: u64,
    /// Extra copies of a payment id in the committed view of `payments`.
    pub payments_log_dups: u64,
    /// Extra copies of a payment id in the committed view of `entries`.
    pub entries_log_dups: u64,
    /// Coordinator requests.
    pub txn_requests: u64,
    /// Transaction markers written.
    pub markers: u64,
    /// Aborted ranges in the partitions' indexes: a transaction that was
    /// aborted on four partitions counts 4.
    pub aborted_txns: u64,
    /// Records of aborted transactions the sink applied (dirty reads).
    pub aborted_applied: u64,
    /// Duplicates the sink's dedupe recognised.
    pub sink_deduplicated: u64,
    /// Most inbox rows held at once (all partitions).
    pub inbox_peak_rows: u64,
    /// Inbox rows evicted by the window.
    pub inbox_evicted: u64,
    /// Card calls answered from an idempotency key.
    pub card_replays: u64,
    /// Rebalances of the sink group.
    pub rebalances: u64,
    /// Offered load on the busiest partition's sink, as a percentage of
    /// what one sink instance can apply (`1e6 / (apply_us + inbox_us)` per
    /// second, without `inbox_us` when there is no inbox).
    pub hottest_partition_load_pct: f64,
}

#[derive(Debug, Clone)]
struct Gen {
    id: String,
    account: String,
    amount: i64,
    arrival: u64,
    partition: u32,
    /// Index of the payment this one resubmits (a client retry).
    original: Option<usize>,
}

#[derive(Debug, Clone)]
struct Flight {
    partition: u32,
    batch: Batch,
    items: Vec<usize>,
    attempt: u32,
    next_send: u64,
    ack_due: Option<u64>,
}

#[derive(Debug, Clone)]
struct ProdInst {
    producer: Producer,
    cut_off: Option<(u64, u64)>,
    pending: Vec<VecDeque<usize>>,
    flights: Vec<Flight>,
    txn_items: Vec<usize>,
    commit_due: bool,
    last_commit: u64,
    dead: bool,
}

#[derive(Debug, Clone)]
struct Proc {
    down_until: u64,
    positions: Vec<u64>,
    producer: Producer,
    last_commit: u64,
}

#[derive(Debug, Clone)]
struct SinkInst {
    name: String,
    down_until: u64,
    paused: Option<(u64, u64)>,
    kicked: bool,
    generation: u32,
    positions: BTreeMap<u32, u64>,
    local_inbox: BTreeMap<u32, Inbox>,
    last_commit: u64,
}

/// The simulation state for one run.
struct Sim<'a> {
    w: &'a Workload,
    s: &'a Strategy,
    broker: Broker,
    coord: Coordinator,
    ledger: LedgerDb,
    card: ExternalApi,
    gens: Vec<Gen>,
    by_id: BTreeMap<String, usize>,
    acked: Vec<bool>,
    insts: Vec<ProdInst>,
    active: usize,
    proc: Proc,
    sinks: Vec<SinkInst>,
    group: ConsumerGroup,
    applied: Vec<u32>,
    charged: Vec<u32>,
    card_calls: Vec<u32>,
    first_apply: Vec<Option<u64>>,
    shard_applies: Vec<u64>,
    // counters
    produce_requests: u64,
    retries: u64,
    broker_dedup: u64,
    fenced: u64,
    offset_commits: u64,
    db_rows: u64,
    sink_dedup: u64,
    rebalances: u64,
    output_appends: u64,
    aborted_txns: u64,
    applied_txn_records: Vec<(u32, u64, u64)>,
}

fn chance(seed: u64, a: u64, b: u64, c: u64, p: f64) -> bool {
    let h = mix(seed ^ mix(a.wrapping_add(1)) ^ mix(b.wrapping_mul(0x9E37) ^ 0x51) ^ mix(c << 3));
    ((h >> 11) as f64 / (1u64 << 53) as f64) < p
}

fn generate(w: &Workload) -> Vec<Gen> {
    let mut r = SplitMix64::new(w.seed);
    let mut out: Vec<Gen> = Vec::new();
    let mut t = 0.0;
    let mean_gap = 1000.0 / w.rate_per_s;
    loop {
        t += r.exp(mean_gap);
        if t >= w.duration_ms as f64 {
            break;
        }
        let account = if r.chance(w.hot_share) {
            "acct-hot".to_string()
        } else {
            format!("acct-{}", r.below(w.accounts as u64))
        };
        let amount = 100 + r.below(9_900) as i64;
        let id = format!("p-{:06}", out.len());
        let partition = crate::broker::partition_for(&account, w.partitions);
        out.push(Gen {
            id,
            account,
            amount,
            arrival: t as u64,
            partition,
            original: None,
        });
    }
    // Client resubmissions: same id, same content, later.
    let mut extra = Vec::new();
    for (i, orig) in out.iter().enumerate() {
        if chance(w.seed, i as u64, 0, 7, w.client_resubmit) {
            let mut g = orig.clone();
            g.arrival += w.resubmit_after_ms;
            g.original = Some(i);
            extra.push(g);
        }
    }
    out.extend(extra);
    out.sort_by_key(|g| g.arrival);
    out
}

impl<'a> Sim<'a> {
    fn new(w: &'a Workload, s: &'a Strategy) -> Self {
        let mut broker = Broker::new();
        broker.create_topic(PAYMENTS, w.partitions, true);
        broker.create_topic(ENTRIES, w.partitions, true);
        let mut coord = Coordinator::new(60_000);
        let gens = generate(w);
        let mut by_id = BTreeMap::new();
        for (i, g) in gens.iter().enumerate() {
            if g.original.is_none() {
                by_id.insert(g.id.clone(), i);
            }
        }
        let n = gens.len();
        let p0 = Self::new_producer(s.producer, &mut coord, &mut broker);
        let proc_producer = Self::proc_producer(s, &mut coord, &mut broker);
        let inbox = match s.inbox_window {
            Some(c) => Inbox::bounded(c),
            None => Inbox::unbounded(),
        };
        let members: Vec<String> = (0..w.sink_instances).map(|i| format!("sink-{i}")).collect();
        let group = ConsumerGroup::new(w.partitions, &members);
        let sinks = members
            .iter()
            .map(|m| SinkInst {
                name: m.clone(),
                down_until: 0,
                paused: None,
                kicked: false,
                generation: group.generation,
                positions: BTreeMap::new(),
                local_inbox: BTreeMap::new(),
                last_commit: 0,
            })
            .collect();
        Sim {
            w,
            s,
            broker,
            coord,
            ledger: LedgerDb::new(w.partitions, || inbox.clone()),
            card: ExternalApi::new("ch"),
            gens,
            by_id,
            acked: vec![false; n],
            insts: vec![ProdInst {
                producer: p0,
                cut_off: None,
                pending: vec![VecDeque::new(); w.partitions as usize],
                flights: Vec::new(),
                txn_items: Vec::new(),
                commit_due: false,
                last_commit: 0,
                dead: false,
            }],
            active: 0,
            proc: Proc {
                down_until: 0,
                positions: vec![0; w.partitions as usize],
                producer: proc_producer,
                // The processor started a little after the producer, so its
                // commits are not aligned with the producer's.
                last_commit: 37,
            },
            sinks,
            group,
            applied: vec![0; n],
            charged: vec![0; n],
            card_calls: vec![0; n],
            first_apply: vec![None; n],
            shard_applies: vec![0; w.partitions as usize],
            produce_requests: 0,
            retries: 0,
            broker_dedup: 0,
            fenced: 0,
            offset_commits: 0,
            db_rows: 0,
            sink_dedup: 0,
            rebalances: 0,
            output_appends: 0,
            aborted_txns: 0,
            applied_txn_records: Vec::new(),
        }
    }

    fn new_producer(mode: Mode, coord: &mut Coordinator, broker: &mut Broker) -> Producer {
        match mode {
            Mode::AtMostOnce | Mode::AtLeastOnce => Producer::plain(mode),
            Mode::Idempotent => Producer::idempotent(coord),
            Mode::Transactional => Producer::transactional(coord, broker, SOURCE_TXN),
        }
    }

    fn proc_producer(s: &Strategy, coord: &mut Coordinator, broker: &mut Broker) -> Producer {
        if s.processor == Commit::Transactional {
            Producer::transactional(coord, broker, PROC_TXN)
        } else {
            Producer::plain(Mode::AtLeastOnce)
        }
    }

    /// The index whose ledger effect a record stands for (a resubmission
    /// counts against the original payment).
    fn canonical(&self, id: &str) -> usize {
        self.by_id[id]
    }

    fn run(mut self) -> Report {
        let end = self.w.duration_ms + self.w.drain_ms;
        let mut next_gen = 0;
        for now in 0..=end {
            while next_gen < self.gens.len() && self.gens[next_gen].arrival <= now {
                let i = next_gen;
                let p = self.gens[i].partition as usize;
                let a = self.active;
                self.insts[a].pending[p].push_back(i);
                next_gen += 1;
            }
            self.faults(now);
            // The coordinator keeps retrying markers that failed.
            self.coord.retry_markers(&mut self.broker);
            for i in 0..self.insts.len() {
                self.producer_tick(i, now);
            }
            // The stages poll at different phases of the poll interval, so a
            // record needs at least one hop of time per stage.
            if now % self.w.poll_ms == 1 {
                self.processor_tick(now);
            }
            if now % self.w.poll_ms == 3 {
                self.sink_tick(now);
            }
        }
        self.report()
    }

    fn faults(&mut self, now: u64) {
        let f = &self.w.faults;
        if let Some(t) = f.zombie_at {
            if now == t {
                let a = self.active;
                self.insts[a].cut_off = Some((t, t + f.zombie_ms));
            }
            if now == t + f.takeover_ms {
                self.take_over(now);
            }
        }
        if let Some((t, p)) = f.failover_at {
            let p = p % self.w.partitions;
            if now == t {
                let part = self.broker.partition_mut(PAYMENTS, p);
                part.fail_over(true);
                part.set_available(false);
                // Acks in flight from the old leader never arrive.
                let timeout = self.w.request_timeout_ms;
                for inst in &mut self.insts {
                    for fl in inst.flights.iter_mut().filter(|fl| fl.partition == p) {
                        if fl.ack_due.take().is_some() {
                            fl.next_send = now + timeout;
                        }
                    }
                }
            }
            if now == t + f.failover_ms {
                self.broker.partition_mut(PAYMENTS, p).set_available(true);
            }
        }
        if f.processor_crash_at == Some(now) {
            // Handled inside the processor tick (the crash point is mid-poll).
        }
        if let Some(t) = f.sink_pause_at {
            if now == t && self.sinks.len() > 1 {
                self.sinks[1].paused = Some((t, t + f.pause_ms));
            }
            if now == t + f.session_ms && self.sinks.len() > 1 {
                self.sinks[1].kicked = true;
                let members: Vec<String> = self
                    .sinks
                    .iter()
                    .filter(|s| !s.kicked)
                    .map(|s| s.name.clone())
                    .collect();
                self.rebalance(&members);
            }
            if now == t + f.pause_ms && self.sinks.len() > 1 {
                // The paused instance wakes up, finds it was kicked out,
                // drops its uncommitted progress and rejoins.
                self.sinks[1].paused = None;
                self.sinks[1].kicked = false;
                self.sinks[1].positions.clear();
                let members: Vec<String> = self.sinks.iter().map(|s| s.name.clone()).collect();
                self.rebalance(&members);
            }
        }
    }

    fn take_over(&mut self, now: u64) {
        let old = self.active;
        let producer = Self::new_producer(self.s.producer, &mut self.coord, &mut self.broker);
        if self.s.producer == Mode::Transactional {
            self.aborted_txns += 1;
        }
        let mut pending = vec![VecDeque::new(); self.w.partitions as usize];
        if self.s.producer != Mode::AtMostOnce {
            // The source hands every unacknowledged payment to the new instance.
            let mut items: Vec<usize> = self.insts[old]
                .flights
                .iter()
                .flat_map(|f| f.items.iter().copied())
                .chain(self.insts[old].txn_items.iter().copied())
                .chain(self.insts[old].pending.iter().flatten().copied())
                .filter(|&i| !self.acked[i])
                .collect();
            items.sort();
            items.dedup();
            for i in items {
                pending[self.gens[i].partition as usize].push_back(i);
            }
        }
        self.insts.push(ProdInst {
            producer,
            cut_off: None,
            pending,
            flights: Vec::new(),
            txn_items: Vec::new(),
            commit_due: false,
            last_commit: now,
            dead: false,
        });
        self.active = self.insts.len() - 1;
        let _ = now;
    }

    fn producer_tick(&mut self, i: usize, now: u64) {
        let w = self.w;
        if self.insts[i].dead {
            return;
        }
        let cut = self.insts[i]
            .cut_off
            .is_some_and(|(a, b)| now >= a && now < b);
        let txn = self.s.producer == Mode::Transactional;
        let ordered = matches!(self.s.producer, Mode::Idempotent | Mode::Transactional);
        // Transaction commit schedule.
        if txn && !cut && now >= self.insts[i].last_commit + w.txn_ms {
            self.insts[i].commit_due = true;
        }
        // New batches.
        if now % w.linger_ms == 0 && !self.insts[i].commit_due {
            for p in 0..w.partitions {
                let in_flight = self.insts[i]
                    .flights
                    .iter()
                    .filter(|f| f.partition == p)
                    .count();
                // With sequence numbers, a new batch must not overtake one
                // that is waiting to be resent (it would be refused as out of
                // order and have to be resent too).
                let resending = ordered
                    && self.insts[i]
                        .flights
                        .iter()
                        .any(|f| f.partition == p && f.attempt > 0 && f.ack_due.is_none());
                if in_flight >= w.max_in_flight
                    || resending
                    || self.insts[i].pending[p as usize].is_empty()
                {
                    continue;
                }
                let mut items = Vec::new();
                while items.len() < w.max_batch {
                    match self.insts[i].pending[p as usize].pop_front() {
                        Some(x) => items.push(x),
                        None => break,
                    }
                }
                let records = items
                    .iter()
                    .map(|&x| {
                        let g = &self.gens[x];
                        let pay = Payment {
                            id: g.id.clone(),
                            account: g.account.clone(),
                            amount: g.amount,
                        };
                        (g.id.clone(), pay.value())
                    })
                    .collect();
                let batch = self.insts[i].producer.batch(PAYMENTS, p, records);
                self.insts[i].flights.push(Flight {
                    partition: p,
                    batch,
                    items,
                    attempt: 0,
                    next_send: now,
                    ack_due: None,
                });
            }
        }
        // Sends, retries and acks.
        let mut k = 0;
        while k < self.insts[i].flights.len() {
            let mut fl = self.insts[i].flights[k].clone();
            let mut done = false;
            if fl.ack_due.is_some_and(|t| t <= now) {
                // Acked.
                if txn {
                    self.insts[i].txn_items.extend(fl.items.iter().copied());
                } else {
                    for &x in &fl.items {
                        self.acked[x] = true;
                    }
                }
                done = true;
            } else if fl.ack_due.is_none() && fl.next_send <= now {
                fl.attempt += 1;
                if fl.attempt > 1 {
                    self.retries += 1;
                }
                let key = fl.items[0] as u64;
                let lost = cut || chance(w.seed, key, fl.attempt as u64, 1, w.request_loss);
                if !self.s.producer.retries() {
                    // At-most-once: the source counts it as sent either way.
                    for &x in &fl.items {
                        self.acked[x] = true;
                    }
                    if !lost {
                        self.produce_requests += 1;
                        let _ = self.insts[i].producer.send(
                            &mut self.coord,
                            &mut self.broker,
                            PAYMENTS,
                            fl.partition,
                            &fl.batch,
                            now,
                        );
                    }
                    done = true;
                } else if lost {
                    fl.next_send = now + w.request_timeout_ms;
                } else {
                    self.produce_requests += 1;
                    let r = self.insts[i].producer.send(
                        &mut self.coord,
                        &mut self.broker,
                        PAYMENTS,
                        fl.partition,
                        &fl.batch,
                        now,
                    );
                    match r {
                        Ok(_) | Err(SendError::Append(AppendError::StaleSequence)) => {
                            if matches!(r, Ok(crate::broker::Appended::Duplicate(_))) {
                                self.broker_dedup += 1;
                            }
                            if chance(w.seed, key, fl.attempt as u64, 2, w.ack_loss) {
                                fl.next_send = now + w.request_timeout_ms;
                            } else {
                                fl.ack_due = Some(now + w.rtt_ms);
                            }
                        }
                        Err(SendError::Append(AppendError::Fenced { .. }))
                        | Err(SendError::Txn(TxnError::Fenced)) => {
                            self.kill(i);
                            return;
                        }
                        Err(SendError::Append(AppendError::OutOfOrder { .. })) => {
                            // An earlier batch is being resent: go right after it.
                            let before = self.insts[i].flights[..k]
                                .iter()
                                .filter(|f| f.partition == fl.partition && f.ack_due.is_none())
                                .map(|f| f.next_send)
                                .max();
                            fl.next_send =
                                before.unwrap_or(now + w.request_timeout_ms).max(now + 1);
                        }
                        Err(_) => {
                            fl.next_send = now + w.request_timeout_ms;
                        }
                    }
                }
            }
            if done {
                self.insts[i].flights.remove(k);
            } else {
                self.insts[i].flights[k] = fl;
                k += 1;
            }
        }
        // Commit when due and nothing is in flight.
        if txn && self.insts[i].commit_due && self.insts[i].flights.is_empty() && !cut {
            let had = !self.insts[i].txn_items.is_empty();
            if had {
                match self.insts[i]
                    .producer
                    .end(&mut self.coord, &mut self.broker, true)
                {
                    // MarkerFailed: the commit is decided and logged; the
                    // coordinator writes the markers when it can.
                    Ok(_) | Err(SendError::Txn(TxnError::MarkerFailed(_))) => {
                        for x in std::mem::take(&mut self.insts[i].txn_items) {
                            self.acked[x] = true;
                        }
                    }
                    Err(_) => {
                        self.kill(i);
                        return;
                    }
                }
            }
            self.insts[i].commit_due = false;
            self.insts[i].last_commit = now;
        }
    }

    fn kill(&mut self, i: usize) {
        self.fenced += 1;
        let inst = &mut self.insts[i];
        inst.dead = true;
        inst.flights.clear();
        inst.txn_items.clear();
        for q in &mut inst.pending {
            q.clear();
        }
    }

    fn processor_tick(&mut self, now: u64) {
        let w = self.w;
        let s = self.s;
        if now < self.proc.down_until {
            return;
        }
        if self.proc.down_until > 0
            && now >= self.proc.down_until
            && self.proc.down_until != u64::MAX
        {
            // Restart: committed offsets, and a new transactional instance
            // (which aborts the crashed instance's open transaction).
            self.proc.down_until = 0;
            for p in 0..w.partitions {
                self.proc.positions[p as usize] =
                    self.broker.offsets.committed(PROC_GROUP, PAYMENTS, p);
            }
            if s.processor == Commit::Transactional {
                self.proc.producer =
                    Producer::transactional(&mut self.coord, &mut self.broker, PROC_TXN);
                self.aborted_txns += 1;
            }
            self.proc.last_commit = now;
        }
        let crash = w
            .faults
            .processor_crash_at
            .is_some_and(|t| now >= t && now < t + w.poll_ms);
        let iso = if s.producer == Mode::Transactional {
            Isolation::ReadCommitted
        } else {
            Isolation::ReadUncommitted
        };
        for p in 0..w.partitions {
            let pos = self.proc.positions[p as usize];
            let f = self.broker.fetch(PAYMENTS, p, pos, iso, 500);
            if f.next_offset == pos {
                continue;
            }
            if s.processor == Commit::BeforeProcessing {
                self.broker
                    .offsets
                    .commit(PROC_GROUP, PAYMENTS, p, f.next_offset);
                self.offset_commits += 1;
            }
            self.proc.positions[p as usize] = f.next_offset;
            if crash && s.processor == Commit::BeforeProcessing {
                continue; // committed, crashed before writing the output
            }
            if f.records.is_empty() {
                continue;
            }
            let records = f
                .records
                .iter()
                .map(|r| (r.key.clone(), r.value.clone()))
                .collect();
            let batch = self.proc.producer.batch(ENTRIES, p, records);
            self.output_appends += 1;
            let _ =
                self.proc
                    .producer
                    .send(&mut self.coord, &mut self.broker, ENTRIES, p, &batch, now);
        }
        if crash {
            self.proc.down_until = now + w.faults.restart_ms;
            return;
        }
        match s.processor {
            Commit::BeforeProcessing => {}
            Commit::AfterProcessing => {
                if now >= self.proc.last_commit + w.commit_ms {
                    for p in 0..w.partitions {
                        let pos = self.proc.positions[p as usize];
                        self.broker.offsets.commit(PROC_GROUP, PAYMENTS, p, pos);
                        self.offset_commits += 1;
                    }
                    self.proc.last_commit = now;
                }
            }
            Commit::Transactional => {
                if now >= self.proc.last_commit + w.txn_ms {
                    let offs: Vec<(&str, u32, u64)> = (0..w.partitions)
                        .map(|p| (PAYMENTS, p, self.proc.positions[p as usize]))
                        .collect();
                    let _ = self.proc.producer.send_offsets(
                        &mut self.coord,
                        &mut self.broker,
                        PROC_GROUP,
                        &offs,
                        now,
                    );
                    let _ = self
                        .proc
                        .producer
                        .end(&mut self.coord, &mut self.broker, true);
                    self.proc.last_commit = now;
                }
            }
        }
    }

    fn rebalance(&mut self, members: &[String]) {
        let moved = self.group.rebalance(members);
        self.rebalances += 1;
        let gen = self.group.generation;
        // A live owner commits what it has processed for a partition it
        // gives up (on revoke); the new owner starts at the committed offset.
        for m in &moved {
            if let Some(from) = &m.from {
                if let Some(si) = self.sinks.iter().position(|s| &s.name == from) {
                    let live = !self.sinks[si].kicked && self.sinks[si].paused.is_none();
                    if let Some(pos) = self.sinks[si].positions.remove(&m.partition) {
                        if live {
                            self.broker
                                .offsets
                                .commit(SINK_GROUP, ENTRIES, m.partition, pos);
                            self.offset_commits += 1;
                        }
                    }
                }
            }
        }
        for s in &mut self.sinks {
            if members.contains(&s.name) {
                s.generation = gen;
            }
        }
    }

    fn sink_start(&self, p: u32) -> u64 {
        match self.s.dedupe {
            Dedupe::OffsetWithOutput => self
                .ledger
                .shards
                .get(&p)
                .and_then(|sh| sh.stored_offset)
                .unwrap_or_else(|| self.broker.offsets.committed(SINK_GROUP, ENTRIES, p)),
            _ => self.broker.offsets.committed(SINK_GROUP, ENTRIES, p),
        }
    }

    fn sink_tick(&mut self, now: u64) {
        let w = self.w;
        let s = self.s;
        let per_record = w.apply_us
            + if s.dedupe == Dedupe::Inbox {
                w.inbox_us
            } else {
                0
            };
        let crash_now = w
            .faults
            .sink_crash_at
            .is_some_and(|t| now >= t && now < t + w.poll_ms);
        for si in 0..self.sinks.len() {
            let name = self.sinks[si].name.clone();
            if now < self.sinks[si].down_until || self.sinks[si].kicked {
                continue;
            }
            if self.sinks[si]
                .paused
                .is_some_and(|(a, b)| now >= a && now < b)
            {
                continue;
            }
            if self.sinks[si].down_until > 0 {
                // Restarted: positions come from the committed offsets.
                self.sinks[si].down_until = 0;
                self.sinks[si].positions.clear();
            }
            let owned: Vec<u32> = self
                .group
                .assignment
                .get(&name)
                .cloned()
                .unwrap_or_default();
            let mut budget = w.poll_ms * 1000;
            for &p in &owned {
                if !self.sinks[si].positions.contains_key(&p) {
                    let start = self.sink_start(p);
                    self.sinks[si].positions.insert(p, start);
                }
            }
            // Share the poll's budget fairly between owned partitions.
            let share = (budget / per_record) as usize / owned.len().max(1);
            for &p in &owned {
                let pos = self.sinks[si].positions[&p];
                let f = self
                    .broker
                    .fetch(ENTRIES, p, pos, s.sink_isolation, share.max(1));
                if f.next_offset == pos {
                    continue;
                }
                if s.sink_commit_first {
                    self.broker
                        .offsets
                        .commit(SINK_GROUP, ENTRIES, p, f.next_offset);
                    self.offset_commits += 1;
                    self.sinks[si].positions.insert(p, f.next_offset);
                    if crash_now && si == 0 {
                        continue; // committed, crashed before applying
                    }
                }
                for r in &f.records {
                    budget = budget.saturating_sub(per_record);
                    self.apply_record(si, p, r, now);
                }
                self.sinks[si].positions.insert(p, f.next_offset);
            }
            if crash_now && si == 0 {
                self.sinks[si].down_until = now + w.faults.restart_ms;
                continue;
            }
            if !s.sink_commit_first
                && s.dedupe != Dedupe::OffsetWithOutput
                && now >= self.sinks[si].last_commit + w.commit_ms
                && self.group.accepts(self.sinks[si].generation)
            {
                self.sinks[si].last_commit = now;
                let positions: Vec<(u32, u64)> = self.sinks[si]
                    .positions
                    .iter()
                    .map(|(p, o)| (*p, *o))
                    .collect();
                for (p, o) in positions {
                    self.broker.offsets.commit(SINK_GROUP, ENTRIES, p, o);
                    self.offset_commits += 1;
                }
            }
        }
    }

    fn apply_record(&mut self, si: usize, p: u32, r: &crate::broker::Record, now: u64) {
        let s = self.s;
        let Some(pay) = Payment::parse(&r.key, &r.value) else {
            return;
        };
        let idx = self.canonical(&pay.id);
        // Dedupe check (before any side effect).
        let dup = match (s.dedupe, s.state) {
            (Dedupe::None, _) => false,
            (Dedupe::Inbox, StateLocation::WithPartition) => {
                self.ledger.shard(p).inbox.contains(&pay.id)
            }
            (Dedupe::Inbox, StateLocation::ConsumerLocal) => self.sinks[si]
                .local_inbox
                .get(&p)
                .is_some_and(|i| i.contains(&pay.id)),
            (Dedupe::OffsetWithOutput, _) => self
                .ledger
                .shard(p)
                .stored_offset
                .is_some_and(|o| r.offset < o),
        };
        if dup {
            self.sink_dedup += 1;
            return;
        }
        // The card call: retried until a response arrives.
        let key = if s.card_keys {
            Some(pay.id.as_str())
        } else {
            None
        };
        loop {
            self.card_calls[idx] += 1;
            let before = self.card.effects().len();
            self.card.call(key, &pay.account, pay.amount, now);
            if self.card.effects().len() > before {
                self.charged[idx] += 1;
            }
            let lost = chance(
                self.w.seed,
                idx as u64,
                self.card_calls[idx] as u64,
                3,
                self.w.card_loss,
            );
            if !lost || self.card_calls[idx] > 20 {
                break;
            }
        }
        // One local transaction: ledger entry + inbox row or stored offset.
        let shard = self.ledger.shard(p);
        let mut t = shard.begin();
        t.credit(&pay.account, pay.amount);
        match (s.dedupe, s.state) {
            (Dedupe::Inbox, StateLocation::WithPartition) => t.remember(&pay.id, r.offset),
            (Dedupe::OffsetWithOutput, _) => t.store_offset(r.offset + 1),
            _ => {}
        }
        self.db_rows += t.rows();
        shard.commit(t);
        if s.dedupe == Dedupe::Inbox && s.state == StateLocation::ConsumerLocal {
            let window = s.inbox_window;
            let inbox = self.sinks[si]
                .local_inbox
                .entry(p)
                .or_insert_with(|| match window {
                    Some(c) => Inbox::bounded(c),
                    None => Inbox::unbounded(),
                });
            let mut tmp = crate::ledger::Shard::new(p, std::mem::take(inbox));
            let mut t2 = tmp.begin();
            t2.remember(&pay.id, r.offset);
            tmp.commit(t2);
            self.db_rows += 1;
            *self.sinks[si].local_inbox.get_mut(&p).expect("present") = tmp.inbox;
        }
        if r.transactional {
            // Whether it belonged to an aborted transaction is known only
            // once the transaction ends; checked in the report.
            self.applied_txn_records.push((p, r.offset, r.pid));
        }
        self.applied[idx] += 1;
        self.shard_applies[p as usize] += 1;
        if self.first_apply[idx].is_none() {
            self.first_apply[idx] = Some(now);
        }
    }

    fn report(self) -> Report {
        let w = self.w;
        let originals: Vec<usize> = self.by_id.values().copied().collect();
        let hist = Histogram::fine_us();
        let mut losses = 0;
        let mut dups = 0;
        let mut double = 0;
        let mut expected_total = 0i64;
        for &i in &originals {
            expected_total += self.gens[i].amount;
            match self.first_apply[i] {
                Some(t) => hist.observe((t.saturating_sub(self.gens[i].arrival)).max(1) * 1000),
                None => losses += 1,
            }
            dups += self.applied[i].saturating_sub(1) as u64;
            double += self.charged[i].saturating_sub(1) as u64;
        }
        let payments = originals.len() as u64;
        let (p50, p95, p99) = hist.percentiles();
        let ops = self.produce_requests
            + self.output_appends
            + self.coord.requests
            + self.coord.markers
            + self.offset_commits
            + self.db_rows
            + self.card.calls;
        let inbox_peak: u64 = match self.s.state {
            StateLocation::WithPartition => self
                .ledger
                .shards
                .values()
                .map(|s| s.inbox.peak() as u64)
                .sum(),
            StateLocation::ConsumerLocal => self
                .sinks
                .iter()
                .flat_map(|s| s.local_inbox.values())
                .map(|i| i.peak() as u64)
                .sum(),
        };
        let evicted: u64 = self.ledger.shards.values().map(|s| s.inbox.evicted()).sum();
        let mut arrivals = vec![0u64; w.partitions as usize];
        for g in &self.gens {
            arrivals[g.partition as usize] += 1;
        }
        let busiest = *arrivals.iter().max().unwrap_or(&0) as f64;
        let per_record = w.apply_us
            + if self.s.dedupe == Dedupe::Inbox {
                w.inbox_us
            } else {
                0
            };
        let capacity = w.duration_ms as f64 * 1000.0 / per_record as f64;
        let aborted = self.broker.partition_count(ENTRIES).max(1);
        let aborted_txns = (0..aborted)
            .map(|p| self.broker.partition(ENTRIES, p).aborted().len() as u64)
            .sum::<u64>()
            + (0..self.broker.partition_count(PAYMENTS))
                .map(|p| self.broker.partition(PAYMENTS, p).aborted().len() as u64)
                .sum::<u64>();
        let _ = self.aborted_txns;
        let aborted_applied = self
            .applied_txn_records
            .iter()
            .filter(|(p, off, pid)| {
                self.broker
                    .partition(ENTRIES, *p)
                    .aborted()
                    .iter()
                    .any(|a| a.pid == *pid && a.first <= *off && *off <= a.last)
            })
            .count() as u64;
        Report {
            name: self.s.name.to_string(),
            payments,
            applied: self.ledger.entries().saturating_sub(dups),
            losses,
            duplicates: dups,
            double_charges: double,
            ledger_error_cents: self.ledger.total() - expected_total,
            p50_us: p50,
            p95_us: p95,
            p99_us: p99,
            ops_per_payment: round_to(ops as f64 / payments.max(1) as f64, 2),
            produce_requests: self.produce_requests,
            producer_retries: self.retries,
            broker_deduplicated: self.broker_dedup,
            fenced: self.fenced,
            payments_log_dups: log_dups(&self.broker, PAYMENTS),
            entries_log_dups: log_dups(&self.broker, ENTRIES),
            txn_requests: self.coord.requests,
            markers: self.coord.markers,
            aborted_txns,
            aborted_applied,
            sink_deduplicated: self.sink_dedup,
            inbox_peak_rows: inbox_peak,
            inbox_evicted: evicted,
            card_replays: self.card.replays,
            rebalances: self.rebalances,
            hottest_partition_load_pct: round_to(100.0 * busiest / capacity, 1),
        }
    }
}

/// Extra copies of a key in a topic's committed (`read_committed`) view.
fn log_dups(b: &Broker, topic: &str) -> u64 {
    let mut seen = std::collections::BTreeSet::new();
    let mut dups = 0;
    for p in 0..b.partition_count(topic) {
        let part = b.partition(topic, p);
        let f = part.fetch(0, Isolation::ReadCommitted, usize::MAX);
        for r in f.records {
            if !seen.insert(r.key) {
                dups += 1;
            }
        }
    }
    dups
}

/// Run one strategy on one workload.
pub fn simulate(w: &Workload, s: &Strategy) -> Report {
    Sim::new(w, s).run()
}

/// Every standard strategy on the standard workload.
pub fn run_standard() -> (Workload, Vec<Report>) {
    let w = standard_workload();
    let reports = standard_strategies()
        .iter()
        .map(|s| simulate(&w, s))
        .collect();
    (w, reports)
}

/// The inbox window sweep: the inbox strategy with these windows per
/// partition (`None`: unbounded).
pub fn window_sweep(w: &Workload, windows: &[Option<usize>]) -> Vec<(Option<usize>, Report)> {
    windows
        .iter()
        .map(|win| {
            let s = Strategy {
                name: "inbox",
                dedupe: Dedupe::Inbox,
                inbox_window: *win,
                ..Strategy::BASE
            };
            (*win, simulate(w, &s))
        })
        .collect()
}

/// The transaction interval sweep for the end-to-end strategy.
pub fn txn_interval_sweep(w: &Workload, intervals: &[u64]) -> Vec<(u64, Report)> {
    intervals
        .iter()
        .map(|&ms| {
            let w2 = Workload {
                txn_ms: ms,
                ..w.clone()
            };
            (ms, simulate(&w2, &end_to_end()))
        })
        .collect()
}

/// Partition scaling: the end-to-end strategy at `rate_per_s` with a
/// sink instance per partition, for each (partitions, hot share).
pub fn partition_sweep(
    w: &Workload,
    rate_per_s: f64,
    apply_us: u64,
    configs: &[(u32, f64)],
) -> Vec<(u32, f64, Report)> {
    configs
        .iter()
        .map(|&(parts, hot)| {
            let w2 = Workload {
                partitions: parts,
                sink_instances: parts as usize,
                rate_per_s,
                apply_us,
                hot_share: hot,
                ..w.clone()
            };
            (parts, hot, simulate(&w2, &end_to_end()))
        })
        .collect()
}

/// Memory of an inbox holding `rate_per_s x window_s` ids, bytes.
pub fn inbox_bytes(rate_per_s: f64, window_s: f64) -> u64 {
    (rate_per_s * window_s) as u64 * INBOX_ENTRY_BYTES
}

#[cfg(test)]
mod tests {
    use super::*;

    fn small() -> Workload {
        Workload {
            duration_ms: 2_000,
            drain_ms: 1_500,
            rate_per_s: 500.0,
            faults: Faults {
                zombie_at: Some(300),
                failover_at: Some((700, 1)),
                processor_crash_at: Some(1_000),
                sink_crash_at: Some(1_200),
                sink_pause_at: Some(1_500),
                ..Faults::standard()
            },
            ..standard_workload()
        }
    }

    #[test]
    fn generation_is_deterministic_and_resubmits_some() {
        let w = small();
        let a = generate(&w);
        let b = generate(&w);
        assert_eq!(a.len(), b.len());
        assert!(a.windows(2).all(|x| x[0].arrival <= x[1].arrival));
        assert!(a.iter().any(|g| g.original.is_some()));
        assert_eq!(a[3].id, b[3].id);
    }

    #[test]
    fn every_payment_is_accounted_for() {
        let w = small();
        for s in standard_strategies() {
            let r = simulate(&w, &s);
            assert_eq!(r.applied + r.losses, r.payments, "{}", s.name);
            assert!(r.payments > 900, "{}", s.name);
        }
    }

    #[test]
    fn the_end_to_end_strategy_is_exact_and_at_most_once_loses() {
        let w = small();
        let e = simulate(&w, &end_to_end());
        assert_eq!(
            (
                e.losses,
                e.duplicates,
                e.double_charges,
                e.ledger_error_cents
            ),
            (0, 0, 0, 0)
        );
        assert!(e.fenced >= 1, "the zombie producer was fenced");
        let amo = simulate(&w, &standard_strategies()[0]);
        assert!(amo.losses > 0);
        let alo = simulate(&w, &standard_strategies()[1]);
        assert_eq!(alo.losses, 0);
        assert!(alo.duplicates > 0);
        assert_eq!(inbox_bytes(1_000.0, 2.0), 2_000 * INBOX_ENTRY_BYTES);
    }

    #[test]
    fn same_inputs_same_report() {
        let w = small();
        let s = end_to_end();
        assert_eq!(simulate(&w, &s), simulate(&w, &s));
    }
}
