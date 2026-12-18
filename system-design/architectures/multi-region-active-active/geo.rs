//! Three regions serving reads and writes locally, replicating to each
//! other asynchronously, on one virtual clock.
//!
//! A request goes: client, geo routing ([`crate::router`]), the region's
//! worker queue (capacity), then one of:
//!
//! * a **local** read or write (the common case: one client round trip and
//!   no cross-region hop),
//! * a **forward** to another region: the key's home region under the
//!   home-region strategy, the username's home for single-home uniqueness,
//!   or a region that has the client's session writes,
//! * a **majority round** for a username under consensus uniqueness.
//!
//! Every write is appended to the region's replication log with a sequence
//! number and shipped to both peers in batches every few milliseconds over
//! the simulated WAN ([`crate::net`]). Receivers apply each origin's writes
//! in order (so `applied[origin]` is a version-vector entry), ignore
//! duplicates, and acknowledge; senders keep a window of unacknowledged
//! entries and resend from the last acknowledgement when a timer expires
//! (go-back-N), so loss, duplication and reordering are all survivable.
//! Records are merged state-based ([`crate::store`]), so applying twice or
//! late is harmless. When a log has to be truncated before a peer received
//! it, Merkle-tree anti-entropy ([`crate::merkle`]) repairs the peer.
//!
//! Conflicts are handled by the configured [`Strategy`]: last writer wins on
//! hybrid logical clocks, CRDTs, or per-key home regions that serialise all
//! writes of a key in one place.
//!
//! Nothing reads the wall clock: events are processed in (time, sequence)
//! order from one queue, and every random draw comes from seeded
//! generators, so a run is identical on every machine.
//!
//! Author: Animesh Kumar Dubey

use crate::directory::{default_home, group_of, Directory, Move, SHARDS};
use crate::hlc::{Clock, ClockMode};
use crate::merkle::{bucket, MerkleTree};
use crate::metrics::Histogram;
use crate::net::{nearest, Net, REGION_ONE_WAY_US};
use crate::rng::SplitMix64;
use crate::router::{Router, RouterConfig};
use crate::session::VersionVector;
use crate::store::{OrSet, PnCounter, Record, Reg, Store, N, REGION_NAMES};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// How concurrent writes to one key are reconciled.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Strategy {
    /// Every region writes locally; registers, counters and sets are all
    /// last-writer-wins registers (read-modify-write for counters and
    /// sets). Fast and always available; concurrent updates are lost.
    Lww,
    /// Every region writes locally; counters and sets are CRDTs that merge
    /// exactly, registers are last-writer-wins.
    Crdt,
    /// Each key group has a home region; other regions forward writes to
    /// it, so writes to a key are serialised. No lost updates; writes from
    /// elsewhere pay a cross-region round trip and fail when the home is
    /// unreachable.
    Home,
}

impl Strategy {
    /// `lww`, `crdt` or `home`.
    pub fn as_str(self) -> &'static str {
        match self {
            Strategy::Lww => "lww",
            Strategy::Crdt => "crdt",
            Strategy::Home => "home",
        }
    }

    /// Parse [`Strategy::as_str`].
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "lww" => Some(Strategy::Lww),
            "crdt" => Some(Strategy::Crdt),
            "home" => Some(Strategy::Home),
            _ => None,
        }
    }
}

/// How a globally unique name (a username) is claimed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UniqueMode {
    /// Check and write in the local region only (broken: two regions can
    /// both say yes).
    Local,
    /// Forward every claim for a name to that name's single home region.
    SingleHome,
    /// Reserve the name in a majority (2 of 3) of regions before saying yes.
    Majority,
}

impl UniqueMode {
    /// `local`, `single-home` or `majority`.
    pub fn as_str(self) -> &'static str {
        match self {
            UniqueMode::Local => "local",
            UniqueMode::SingleHome => "single-home",
            UniqueMode::Majority => "majority",
        }
    }

    /// Parse [`UniqueMode::as_str`].
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "local" => Some(UniqueMode::Local),
            "single-home" => Some(UniqueMode::SingleHome),
            "majority" => Some(UniqueMode::Majority),
            _ => None,
        }
    }
}

/// Everything that can be tuned.
#[derive(Debug, Clone, PartialEq)]
pub struct Config {
    /// Conflict strategy.
    pub strategy: Strategy,
    /// Username uniqueness.
    pub unique: UniqueMode,
    /// How writes are timestamped.
    pub clock: ClockMode,
    /// Each region's clock error.
    pub skew_us: [i64; N],
    /// Seed for every random draw.
    pub seed: u64,
    /// Routing and health checks.
    pub router: RouterConfig,
    /// How often each region ships its log.
    pub ship_interval_us: u64,
    /// Most entries in one replication message.
    pub max_batch: usize,
    /// Most entries in flight (sent, not acknowledged) per link.
    pub window: u64,
    /// Resend from the last acknowledgement after this long without
    /// progress.
    pub retransmit_us: u64,
    /// Most entries a region keeps in its log; beyond that the oldest are
    /// dropped even if a peer has not received them (that peer then needs
    /// anti-entropy).
    pub log_cap: usize,
    /// Periodic anti-entropy between every pair of regions (`None`: only
    /// when a log was truncated).
    pub ae_interval_us: Option<u64>,
    /// Merkle tree depth (2^depth buckets).
    pub merkle_depth: u32,
    /// How long a read waits for replication to satisfy a session token
    /// before forwarding.
    pub session_wait_us: u64,
    /// How long a forwarded request or a majority round may take.
    pub forward_timeout_us: u64,
    /// How long a client waits on a region that does not answer.
    pub connect_timeout_us: u64,
    /// Extra attempts a client makes (other region on connection failure,
    /// jittered backoff on a retryable refusal).
    pub client_retries: u32,
    /// Base of the exponential backoff between attempts.
    pub retry_backoff_us: u64,
    /// Workers per region (0: unlimited capacity).
    pub workers: [usize; N],
    /// Service time of one request in a region.
    pub service_us: u64,
    /// Mean of the exponential extra service time.
    pub service_jitter_us: u64,
    /// Longest a request may wait for a worker before it is shed.
    pub max_queue_us: u64,
    /// A recovering region rejoins rotation only once its inbound backlog
    /// is at most `ready_backlog` entries.
    pub gate_failback: bool,
    /// Entries of backlog that still count as caught up.
    pub ready_backlog: u64,
    /// Home strategy: fail a dead region's groups over to the nearest
    /// healthy region after it has been unhealthy this long.
    pub failover_after_us: Option<u64>,
    /// Single-home uniqueness: one region for every name (`None`: by hash).
    pub unique_home: Option<usize>,
}

impl Config {
    /// The lesson's defaults with the given strategy.
    pub fn lesson(strategy: Strategy) -> Self {
        Config {
            strategy,
            unique: UniqueMode::Majority,
            clock: ClockMode::Hybrid,
            skew_us: [0; N],
            seed: 42,
            router: RouterConfig::default(),
            ship_interval_us: 5_000,
            max_batch: 200,
            window: 2_000,
            retransmit_us: 1_000_000,
            log_cap: 1_000_000,
            ae_interval_us: None,
            merkle_depth: 10,
            session_wait_us: 250_000,
            forward_timeout_us: 1_000_000,
            connect_timeout_us: 300_000,
            client_retries: 2,
            retry_backoff_us: 50_000,
            workers: [0; N],
            service_us: 2_000,
            service_jitter_us: 500,
            max_queue_us: 250_000,
            gate_failback: true,
            ready_backlog: 100,
            failover_after_us: Some(2_000_000),
            unique_home: None,
        }
    }
}

/// A client operation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Op {
    /// Read a key.
    Get {
        /// The key.
        key: String,
    },
    /// Write a register.
    Put {
        /// The key.
        key: String,
        /// The value.
        value: String,
    },
    /// Add to a counter.
    Incr {
        /// The key.
        key: String,
        /// The amount (may be negative).
        by: i64,
    },
    /// Add an element to a set.
    SetAdd {
        /// The key.
        key: String,
        /// The element.
        elem: String,
    },
    /// Remove an element from a set.
    SetRemove {
        /// The key.
        key: String,
        /// The element.
        elem: String,
    },
    /// Claim a globally unique name for a user.
    Claim {
        /// The name.
        name: String,
        /// Who claims it.
        user: String,
    },
}

impl Op {
    /// A short name for logs and metrics.
    pub fn kind(&self) -> &'static str {
        match self {
            Op::Get { .. } => "get",
            Op::Put { .. } => "put",
            Op::Incr { .. } => "incr",
            Op::SetAdd { .. } => "set_add",
            Op::SetRemove { .. } => "set_remove",
            Op::Claim { .. } => "claim",
        }
    }

    /// The key the operation touches.
    pub fn key(&self) -> String {
        match self {
            Op::Get { key }
            | Op::Put { key, .. }
            | Op::Incr { key, .. }
            | Op::SetAdd { key, .. }
            | Op::SetRemove { key, .. } => key.clone(),
            Op::Claim { name, .. } => format!("uname:{name}"),
        }
    }

    /// True for everything but a read.
    pub fn is_write(&self) -> bool {
        !matches!(self, Op::Get { .. })
    }
}

/// A request from a client at location `from` (see [`crate::net::LOCATIONS`]).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    /// Client location.
    pub from: usize,
    /// What to do.
    pub op: Op,
    /// Session token (read-your-writes), if the client keeps one.
    pub token: Option<VersionVector>,
    /// Send to this region, bypassing routing and client failover.
    pub pin: Option<usize>,
}

impl Request {
    /// A routed request without a session token.
    pub fn new(from: usize, op: Op) -> Self {
        Request {
            from,
            op,
            token: None,
            pin: None,
        }
    }

    /// With a session token.
    pub fn with_token(mut self, t: VersionVector) -> Self {
        self.token = Some(t);
        self
    }

    /// Pinned to one region.
    pub fn pinned(mut self, region: usize) -> Self {
        self.pin = Some(region);
        self
    }
}

/// How a request ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    /// Done.
    Ok,
    /// Read of a key that does not exist.
    NotFound,
    /// The name is taken (or contended).
    Conflict,
    /// No region could serve it (down, partitioned, moving).
    Unavailable,
    /// A forwarded request or majority round did not answer in time (a
    /// write may or may not have happened).
    Timeout,
    /// Shed: the region's queue was too long.
    Overloaded,
}

impl Outcome {
    /// Label for logs and metrics.
    pub fn as_str(self) -> &'static str {
        match self {
            Outcome::Ok => "ok",
            Outcome::NotFound => "not_found",
            Outcome::Conflict => "conflict",
            Outcome::Unavailable => "unavailable",
            Outcome::Timeout => "timeout",
            Outcome::Overloaded => "overloaded",
        }
    }

    /// The HTTP status the service answers with.
    pub fn http_status(self) -> u16 {
        match self {
            Outcome::Ok => 200,
            Outcome::NotFound => 404,
            Outcome::Conflict => 409,
            Outcome::Unavailable | Outcome::Overloaded => 503,
            Outcome::Timeout => 504,
        }
    }

    /// Did the service answer the request (a not-found or a conflict is an
    /// answer; unavailable, timeout and shed are not)?
    pub fn answered(self) -> bool {
        matches!(self, Outcome::Ok | Outcome::NotFound | Outcome::Conflict)
    }
}

/// A finished request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpResult {
    /// Request id.
    pub id: u64,
    /// Client location.
    pub from: usize,
    /// Operation kind.
    pub kind: &'static str,
    /// Key.
    pub key: String,
    /// Outcome.
    pub outcome: Outcome,
    /// Value read or written.
    pub value: Option<String>,
    /// Why (for refusals), or how.
    pub detail: &'static str,
    /// The region that answered the client.
    pub region: Option<usize>,
    /// The region that executed it (the home or target if forwarded).
    pub executed_at: Option<usize>,
    /// Attempts the client made.
    pub attempts: u32,
    /// Forwarded to another region on the last attempt.
    pub forwarded: bool,
    /// Time spent waiting for replication to satisfy the session token.
    pub session_wait_us: u64,
    /// When the client sent it.
    pub start_us: u64,
    /// When the client got the answer.
    pub end_us: u64,
    /// The client's session token after this request.
    pub token: VersionVector,
    /// The write it made: (region, sequence number).
    pub write: Option<(usize, u64)>,
}

impl OpResult {
    /// Client-observed latency.
    pub fn latency_us(&self) -> u64 {
        self.end_us - self.start_us
    }

    /// Served by the client's nearest region on the first attempt without
    /// a cross-region hop.
    pub fn is_local(&self) -> bool {
        self.region == Some(nearest(self.from)) && !self.forwarded && self.attempts == 1
    }
}

/// One replicated write.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    /// Position in the origin's log.
    pub seq: u64,
    /// The key.
    pub key: String,
    /// The key's record after the write (state-based replication).
    pub rec: Record,
    /// When the origin committed it.
    pub commit_us: u64,
}

impl Entry {
    /// Wire size (key, encoded record, headers).
    pub fn bytes(&self) -> u64 {
        (self.key.len() + self.rec.encode().len() + 24) as u64
    }
}

#[derive(Debug, Clone, Copy, Default)]
struct PeerState {
    acked: u64,
    sent_upto: u64,
    progress_at: u64,
}

/// One region.
#[derive(Debug)]
pub struct Region {
    up: bool,
    store: Store,
    clock: Clock,
    log: VecDeque<Entry>,
    log_first: u64,
    log_end: u64,
    applied: VersionVector,
    peers: [PeerState; N],
    workers: Vec<u64>,
    waiting: Vec<u64>,
    reservations: BTreeMap<String, (String, u64, u32)>,
    released: BTreeSet<(u64, u32)>,
    crashed_at: Option<u64>,
    recovered_at: Option<u64>,
    failed_over: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct FwdRes {
    outcome: Outcome,
    value: Option<String>,
    detail: &'static str,
    retryable: bool,
    write: Option<(usize, u64)>,
    read: Option<(usize, u64)>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum VoteRes {
    Grant,
    DenyTaken,
    DenyReserved,
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum Msg {
    Repl {
        origin: usize,
        entries: Vec<Entry>,
    },
    Ack {
        origin: usize,
        upto: u64,
    },
    Fwd {
        req: u64,
        attempt: u32,
    },
    FwdReply {
        req: u64,
        attempt: u32,
        res: FwdRes,
    },
    Reserve {
        req: u64,
        attempt: u32,
    },
    Vote {
        req: u64,
        attempt: u32,
        res: VoteRes,
        name: String,
    },
    Release {
        req: u64,
        attempt: u32,
        name: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum Ev {
    Dispatch(u64),
    Arrive(u64, usize),
    ConnectFailed(u64, usize),
    Exec(u64, usize),
    ExecFwd(u64, usize, usize, u32),
    ClientReply(u64),
    ForwardTimeout(u64, u32),
    SessionWait(u64, u32),
    ClaimTimeout(u64, u32),
    Deliver(usize, usize, Msg),
    Ship,
    Probe,
    AeTick,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Await {
    Nothing,
    Forward,
    Session,
    Claim,
    Reply,
}

#[derive(Debug, Clone)]
struct Pending {
    req: Request,
    start: u64,
    attempt: u32,
    tried: Vec<usize>,
    region: usize,
    forwarded: bool,
    executed_at: Option<usize>,
    waited: u64,
    wait_since: u64,
    awaiting: Await,
    token: VersionVector,
    grants: u32,
    denies: u32,
    taken: bool,
    granted_by: Vec<usize>,
    // The answer travelling back to the client.
    outcome: Outcome,
    value: Option<String>,
    detail: &'static str,
    retryable: bool,
    write: Option<(usize, u64)>,
}

/// What a region crash left unreplicated.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CrashReport {
    /// The region.
    pub region: usize,
    /// When it crashed.
    pub at_us: u64,
    /// Acknowledged writes no other region had applied at the instant of
    /// the crash (some were still in flight and land later).
    pub unreplicated: u64,
    /// Writes that never reached another region: lost if the region never
    /// comes back. Known once everything in flight has landed (filled in
    /// when the region recovers, or by [`Geo::stranded`]).
    pub stranded: u64,
    /// From the oldest stranded write to the crash: the RPO if the region
    /// is lost.
    pub rpo_us: u64,
}

/// A home-strategy failover of a dead region's groups.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FailoverReport {
    /// The dead region.
    pub region: usize,
    /// Where its groups went.
    pub to: usize,
    /// When.
    pub at_us: u64,
    /// Groups moved.
    pub groups: u64,
    /// Acknowledged writes voided by the fence (data loss).
    pub void_writes: u64,
    /// From the oldest voided write to the crash: the RPO.
    pub rpo_us: u64,
}

/// What one anti-entropy exchange did.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct AeReport {
    /// Merkle node pairs compared.
    pub comparisons: u64,
    /// Levels walked (round trips).
    pub round_trips: u32,
    /// Leaf buckets that differed.
    pub buckets: u64,
    /// Records sent (both directions).
    pub keys_sent: u64,
    /// Keys that really differed before the exchange.
    pub keys_differing: u64,
    /// Keys a full comparison would have sent (both stores).
    pub keys_total: u64,
    /// Modelled duration: round trips times the round trip time.
    pub duration_us: u64,
}

/// Counters the engine keeps.
#[derive(Debug)]
pub struct Stats {
    /// Replication messages sent.
    pub repl_batches: u64,
    /// Entries shipped (including resends).
    pub repl_entries: u64,
    /// Entries resent after a retransmit timer.
    pub retransmits: u64,
    /// Duplicate entries ignored by receivers.
    pub dup_entries: u64,
    /// Entries dropped because an earlier one was missing.
    pub gap_entries: u64,
    /// Last-writer-wins merges that threw a different value away.
    pub lww_discards: u64,
    /// Entries discarded because a failover fenced them out.
    pub fenced: u64,
    /// Replication lag of every applied entry (commit to apply), us.
    pub lag: Histogram,
    /// Largest backlog seen per directed link.
    pub max_backlog: [[u64; N]; N],
    /// Anti-entropy exchanges.
    pub ae_runs: u64,
    /// Totals over every exchange.
    pub ae_total: AeReport,
    /// Requests forwarded to another region.
    pub forwards: u64,
    /// Forwards that timed out.
    pub forward_timeouts: u64,
    /// Reads that waited for a session token.
    pub session_waits: u64,
    /// Reads forwarded because the wait ran out.
    pub session_forwards: u64,
    /// Client retries.
    pub client_retries: u64,
    /// Attempts that found their region down (connect timeout).
    pub connect_failures: u64,
    /// When the last of them happened.
    pub last_connect_failure_us: u64,
    /// Requests shed by a full queue.
    pub shed: u64,
    /// Requests served per region.
    pub served: [u64; N],
    /// Region crashes.
    pub crashes: Vec<CrashReport>,
    /// Home-strategy failovers.
    pub failovers: Vec<FailoverReport>,
    /// Completed moves: (group, duration).
    pub moves: Vec<(String, u64)>,
    /// Recoveries: (region, time until its inbound backlog was drained).
    pub catch_ups: Vec<(usize, u64)>,
}

impl Default for Stats {
    fn default() -> Self {
        Stats {
            repl_batches: 0,
            repl_entries: 0,
            retransmits: 0,
            dup_entries: 0,
            gap_entries: 0,
            lww_discards: 0,
            fenced: 0,
            lag: Histogram::fine_us(),
            max_backlog: [[0; N]; N],
            ae_runs: 0,
            ae_total: AeReport::default(),
            forwards: 0,
            forward_timeouts: 0,
            session_waits: 0,
            session_forwards: 0,
            client_retries: 0,
            connect_failures: 0,
            last_connect_failure_us: 0,
            shed: 0,
            served: [0; N],
            crashes: Vec::new(),
            failovers: Vec::new(),
            moves: Vec::new(),
            catch_ups: Vec::new(),
        }
    }
}

/// The three regions, the network between them, the router and the clock.
pub struct Geo {
    cfg: Config,
    now: u64,
    regions: Vec<Region>,
    net: Net,
    router: Router,
    dir: Directory,
    events: BTreeMap<(u64, u64), Ev>,
    ev_seq: u64,
    pending: BTreeMap<u64, Pending>,
    completed: Vec<OpResult>,
    committed_claims: BTreeSet<u64>,
    next_req: u64,
    rng: SplitMix64,
    moves_in_progress: usize,
    stats: Stats,
    notes: Vec<(u64, String)>,
}

fn rname(r: usize) -> &'static str {
    REGION_NAMES[r]
}

impl Geo {
    /// Three healthy regions at time 0.
    pub fn new(cfg: Config) -> Self {
        let regions = (0..N)
            .map(|r| Region {
                up: true,
                store: Store::new(),
                clock: Clock::new(cfg.clock, r as u8, cfg.skew_us[r]),
                log: VecDeque::new(),
                log_first: 1,
                log_end: 0,
                applied: VersionVector::new(),
                peers: [PeerState::default(); N],
                workers: vec![0; cfg.workers[r]],
                waiting: Vec::new(),
                reservations: BTreeMap::new(),
                released: BTreeSet::new(),
                crashed_at: None,
                recovered_at: None,
                failed_over: false,
            })
            .collect();
        let mut g = Geo {
            net: Net::new(cfg.seed),
            router: Router::new(cfg.router),
            rng: SplitMix64::new(cfg.seed ^ 0x6765_6F00),
            cfg,
            now: 0,
            regions,
            dir: Directory::new(),
            events: BTreeMap::new(),
            ev_seq: 0,
            pending: BTreeMap::new(),
            completed: Vec::new(),
            committed_claims: BTreeSet::new(),
            next_req: 1,
            moves_in_progress: 0,
            stats: Stats::default(),
            notes: Vec::new(),
        };
        g.at(g.cfg.ship_interval_us, Ev::Ship);
        g.at(g.cfg.router.probe_interval_us, Ev::Probe);
        if let Some(i) = g.cfg.ae_interval_us {
            g.at(i, Ev::AeTick);
        }
        g
    }

    // ------------------------------------------------------------------
    // Inspection
    // ------------------------------------------------------------------

    /// The configuration.
    pub fn config(&self) -> &Config {
        &self.cfg
    }

    /// Virtual time, microseconds.
    pub fn now_us(&self) -> u64 {
        self.now
    }

    /// The network (latency, loss, bytes).
    pub fn net(&self) -> &Net {
        &self.net
    }

    /// The network, to change links.
    pub fn net_mut(&mut self) -> &mut Net {
        &mut self.net
    }

    /// The router.
    pub fn router(&self) -> &Router {
        &self.router
    }

    /// The directory of home regions.
    pub fn directory(&self) -> &Directory {
        &self.dir
    }

    /// The counters.
    pub fn stats(&self) -> &Stats {
        &self.stats
    }

    /// Notable events with their time (crashes, health changes, failovers).
    pub fn notes(&self) -> &[(u64, String)] {
        &self.notes
    }

    /// Is the region running?
    pub fn is_up(&self, r: usize) -> bool {
        self.regions[r].up
    }

    /// Region `r`'s store.
    pub fn store(&self, r: usize) -> &Store {
        &self.regions[r].store
    }

    /// The displayed value of `key` in region `r`.
    pub fn value(&self, r: usize, key: &str) -> Option<String> {
        self.regions[r].store.get(key).and_then(|x| x.display())
    }

    /// What region `r` has applied from every region.
    pub fn applied(&self, r: usize) -> VersionVector {
        self.regions[r].applied
    }

    /// Writes made by region `r`.
    pub fn log_end(&self, r: usize) -> u64 {
        self.regions[r].log_end
    }

    /// Entries kept in region `r`'s log.
    pub fn log_len(&self, r: usize) -> usize {
        self.regions[r].log.len()
    }

    /// Writes of `from` that `to` has not applied yet.
    pub fn backlog(&self, from: usize, to: usize) -> u64 {
        self.regions[from].log_end - self.regions[to].applied.0[from]
    }

    /// Age of the oldest write of `from` that `to` has not applied (the
    /// replication lag an operator alerts on), 0 when caught up.
    pub fn lag_us(&self, from: usize, to: usize) -> u64 {
        let next = self.regions[to].applied.0[from] + 1;
        let f = &self.regions[from];
        if next > f.log_end {
            return 0;
        }
        match next.checked_sub(f.log_first) {
            Some(i) => f
                .log
                .get(i as usize)
                .map_or(0, |e| self.now.saturating_sub(e.commit_us)),
            None => f
                .log
                .front()
                .map_or(0, |e| self.now.saturating_sub(e.commit_us)),
        }
    }

    /// Has region `r` applied (nearly) everything its reachable, running
    /// peers have written? (What the readiness gate checks.)
    pub fn ready(&self, r: usize) -> bool {
        self.regions[r].up
            && (0..N).all(|p| {
                p == r
                    || !self.regions[p].up
                    || !self.net.connected(p, r)
                    || self.backlog(p, r) <= self.cfg.ready_backlog
            })
    }

    /// Do all running regions hold identical stores?
    pub fn converged(&self) -> bool {
        let up: Vec<usize> = (0..N).filter(|&r| self.regions[r].up).collect();
        up.windows(2)
            .all(|w| self.regions[w[0]].store == self.regions[w[1]].store)
    }

    /// Keys whose records differ between any two regions.
    pub fn divergent_keys(&self) -> usize {
        let mut keys = BTreeSet::new();
        for a in 0..N {
            for b in a + 1..N {
                keys.extend(self.regions[a].store.differing_keys(&self.regions[b].store));
            }
        }
        keys.len()
    }

    /// The hybrid clock's lead over region `r`'s wall clock.
    pub fn clock_drift_us(&self, r: usize) -> u64 {
        self.regions[r].clock.drift_us(self.now)
    }

    /// Requests in flight.
    pub fn in_flight(&self) -> usize {
        self.pending.len()
    }

    // ------------------------------------------------------------------
    // Running the clock
    // ------------------------------------------------------------------

    fn at(&mut self, t: u64, ev: Ev) {
        self.ev_seq += 1;
        self.events.insert((t.max(self.now), self.ev_seq), ev);
    }

    /// Process every event up to `t` and move the clock to `t`.
    pub fn run_until(&mut self, t: u64) {
        while let Some((&(et, _), _)) = self.events.first_key_value() {
            if et > t {
                break;
            }
            let ((et, _), ev) = self.events.pop_first().expect("event");
            self.now = et;
            self.handle(ev);
        }
        self.now = self.now.max(t);
    }

    /// Advance the clock by `us`.
    pub fn advance(&mut self, us: u64) {
        let t = self.now + us;
        self.run_until(t);
    }

    /// Start a request now; returns its id. Collect it with
    /// [`Geo::take_completed`].
    pub fn submit(&mut self, req: Request) -> u64 {
        let id = self.next_req;
        self.next_req += 1;
        let token = req.token.unwrap_or_default();
        self.pending.insert(
            id,
            Pending {
                region: req.pin.unwrap_or(0),
                req,
                start: self.now,
                attempt: 1,
                tried: Vec::new(),
                forwarded: false,
                executed_at: None,
                waited: 0,
                wait_since: 0,
                awaiting: Await::Nothing,
                token,
                grants: 0,
                denies: 0,
                taken: false,
                granted_by: Vec::new(),
                outcome: Outcome::Ok,
                value: None,
                detail: "",
                retryable: false,
                write: None,
            },
        );
        self.dispatch(id);
        id
    }

    /// Requests finished since the last call, in completion order.
    pub fn take_completed(&mut self) -> Vec<OpResult> {
        std::mem::take(&mut self.completed)
    }

    /// Run one request to completion (the clock moves as far as it takes).
    pub fn call(&mut self, req: Request) -> OpResult {
        let id = self.submit(req);
        loop {
            if let Some(i) = self.completed.iter().position(|r| r.id == id) {
                return self.completed.remove(i);
            }
            let ((et, _), ev) = self.events.pop_first().expect("ticks always pending");
            self.now = et;
            self.handle(ev);
        }
    }

    fn handle(&mut self, ev: Ev) {
        match ev {
            Ev::Dispatch(id) => self.dispatch(id),
            Ev::Arrive(id, r) => self.arrive(id, r),
            Ev::ConnectFailed(id, r) => self.connect_failed(id, r),
            Ev::Exec(id, r) => self.exec(id, r),
            Ev::ExecFwd(id, r, back, a) => self.exec_fwd(id, r, back, a),
            Ev::ClientReply(id) => self.client_reply(id),
            Ev::ForwardTimeout(id, a) => self.forward_timeout(id, a),
            Ev::SessionWait(id, a) => self.session_timeout(id, a),
            Ev::ClaimTimeout(id, a) => self.claim_timeout(id, a),
            Ev::Deliver(from, to, msg) => self.deliver(from, to, msg),
            Ev::Ship => {
                self.ship();
                self.at(self.now + self.cfg.ship_interval_us, Ev::Ship);
            }
            Ev::Probe => {
                self.probe();
                self.at(self.now + self.cfg.router.probe_interval_us, Ev::Probe);
            }
            Ev::AeTick => {
                for a in 0..N {
                    for b in a + 1..N {
                        if self.regions[a].up && self.regions[b].up && self.net.connected(a, b) {
                            self.anti_entropy(a, b);
                        }
                    }
                }
                if let Some(i) = self.cfg.ae_interval_us {
                    self.at(self.now + i, Ev::AeTick);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Faults and operations
    // ------------------------------------------------------------------

    /// Crash region `r` (its disk survives; it can recover).
    pub fn crash(&mut self, r: usize) -> CrashReport {
        let reg = &mut self.regions[r];
        reg.up = false;
        reg.crashed_at = Some(self.now);
        reg.waiting.clear();
        let shipped = (0..N)
            .filter(|&p| p != r)
            .map(|p| self.regions[p].applied.0[r])
            .max()
            .unwrap_or(0);
        let unreplicated = self.regions[r].log_end - shipped;
        let rep = CrashReport {
            region: r,
            at_us: self.now,
            unreplicated,
            stranded: 0,
            rpo_us: 0,
        };
        self.stats.crashes.push(rep);
        self.note(format!(
            "{} crashed ({} writes not yet replicated)",
            rname(r),
            unreplicated
        ));
        rep
    }

    /// Writes of crashed region `r` that no other region has applied (now
    /// that in-flight messages have landed), and the RPO they represent:
    /// from the oldest of them to the crash.
    pub fn stranded(&self, r: usize) -> (u64, u64) {
        let have = (0..N)
            .filter(|&p| p != r)
            .map(|p| self.regions[p].applied.0[r])
            .max()
            .unwrap_or(0);
        let reg = &self.regions[r];
        let crashed = reg.crashed_at.unwrap_or(self.now);
        let n = reg.log_end.saturating_sub(have);
        let rpo = reg
            .log
            .iter()
            .find(|e| e.seq > have)
            .map_or(0, |e| crashed.saturating_sub(e.commit_us));
        (n, rpo)
    }

    /// Bring region `r` back. Writes of it that a failover fenced out are
    /// discarded and repaired from a peer.
    pub fn recover(&mut self, r: usize) {
        let (stranded, rpo) = self.stranded(r);
        if let Some(c) = self.stats.crashes.iter_mut().rev().find(|c| c.region == r) {
            c.stranded = stranded;
            c.rpo_us = rpo;
        }
        let now = self.now;
        let reg = &mut self.regions[r];
        reg.up = true;
        reg.recovered_at = Some(now);
        for w in reg.workers.iter_mut() {
            *w = now;
        }
        for p in reg.peers.iter_mut() {
            p.sent_upto = p.acked;
            p.progress_at = now;
        }
        for p in 0..N {
            if p != r {
                let ps = &mut self.regions[p].peers[r];
                ps.sent_upto = ps.acked;
                ps.progress_at = now;
            }
        }
        let void: Vec<String> = self.regions[r]
            .store
            .iter()
            .filter(|(k, rec)| match rec {
                Record::Reg(g) => self.dir.is_fenced(k, r, g.seq) && g.ts.region as usize == r,
                _ => false,
            })
            .map(|(k, _)| k.clone())
            .collect();
        for k in &void {
            self.regions[r].store.remove(k);
        }
        self.note(format!("{} recovered", rname(r)));
        if !void.is_empty() {
            self.note(format!(
                "{} discarded {} fenced records",
                rname(r),
                void.len()
            ));
            let peer = (0..N)
                .filter(|&p| p != r && self.regions[p].up && self.net.connected(p, r))
                .min_by_key(|&p| REGION_ONE_WAY_US[r][p]);
            if let Some(p) = peer {
                self.anti_entropy(r, p);
            }
        }
    }

    /// Cut the network between two groups of regions.
    pub fn partition(&mut self, a: &[usize], b: &[usize]) {
        self.net.partition(a, b);
        let names = |s: &[usize]| s.iter().map(|&r| rname(r)).collect::<Vec<_>>().join("+");
        self.note(format!("partition {} | {}", names(a), names(b)));
    }

    /// Heal every partition.
    pub fn heal(&mut self) {
        self.net.heal();
        self.note("partition healed".to_string());
    }

    /// Take region `r` out of rotation on purpose (planned evacuation).
    pub fn drain(&mut self, r: usize) {
        self.router.set_drained(r, true);
        self.note(format!("{} drained", rname(r)));
    }

    /// Put a drained region back into rotation.
    pub fn undrain(&mut self, r: usize) {
        self.router.set_drained(r, false);
        self.note(format!("{} back in rotation", rname(r)));
    }

    /// Set a group's home (initial placement).
    pub fn assign_home(&mut self, group: &str, home: usize) {
        self.dir.assign(group, home);
    }

    /// Move a group's home safely: fence the old home, wait until the new
    /// home has applied everything the old one wrote, then flip.
    pub fn start_move(&mut self, group: &str, to: usize) {
        let g = self.dir.group(group);
        if g.home == to || g.moving.is_some() {
            return;
        }
        let fence_seq = self.regions[g.home].log_end;
        self.dir.begin_move(
            group,
            Move {
                to,
                fence_seq,
                started_us: self.now,
            },
        );
        self.moves_in_progress += 1;
        self.check_moves();
    }

    /// Move a group's home at once, without waiting for replication (the
    /// bug the safe move exists to avoid).
    pub fn naive_move(&mut self, group: &str, to: usize) {
        self.dir.flip(group, to);
        self.stats.moves.push((group.to_string(), 0));
    }

    fn check_moves(&mut self) {
        if self.moves_in_progress == 0 {
            return;
        }
        for (group, m) in self.dir.moving() {
            let from = self.dir.group(&group).home;
            if self.regions[m.to].applied.0[from] >= m.fence_seq {
                self.dir.flip(&group, m.to);
                self.moves_in_progress -= 1;
                self.stats.moves.push((group, self.now - m.started_us));
            }
        }
    }

    fn note(&mut self, s: String) {
        self.notes.push((self.now, s));
    }

    // ------------------------------------------------------------------
    // The client side
    // ------------------------------------------------------------------

    fn dispatch(&mut self, id: u64) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        let (loc, pin, attempt) = (p.req.from, p.req.pin, p.attempt);
        let tried = p.tried.clone();
        let region = match pin {
            Some(r) => Some(r),
            None if attempt == 1 => Some(self.router.resolve(loc, self.now)),
            None => self.router.choose(loc, &tried),
        };
        let Some(region) = region else {
            self.finish_now(id, Outcome::Unavailable, "no region left to try");
            return;
        };
        if let Some(p) = self.pending.get_mut(&id) {
            p.region = region;
            p.forwarded = false;
            p.awaiting = Await::Nothing;
        }
        if !self.regions[region].up {
            self.at(
                self.now + self.cfg.connect_timeout_us,
                Ev::ConnectFailed(id, region),
            );
            return;
        }
        let t = self.net.client_trip(loc, region);
        self.at(self.now + t, Ev::Arrive(id, region));
    }

    fn connect_failed(&mut self, id: u64, region: usize) {
        self.stats.connect_failures += 1;
        self.stats.last_connect_failure_us = self.now;
        self.retry_or_fail(id, Outcome::Unavailable, "region down", Some(region));
    }

    fn retry_or_fail(
        &mut self,
        id: u64,
        outcome: Outcome,
        detail: &'static str,
        failed: Option<usize>,
    ) {
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        if p.req.pin.is_none() && p.attempt <= self.cfg.client_retries {
            if let Some(r) = failed {
                p.tried.push(r);
            }
            p.attempt += 1;
            p.awaiting = Await::Nothing;
            let backoff = if failed.is_some() {
                0
            } else {
                // Exponential backoff with jitter in [0.5, 1.5).
                let base = self.cfg.retry_backoff_us << (p.attempt - 2).min(6);
                (base as f64 * (0.5 + self.rng.next_f64())) as u64
            };
            self.stats.client_retries += 1;
            self.at(self.now + backoff, Ev::Dispatch(id));
        } else {
            self.finish_now(id, outcome, detail);
        }
    }

    fn finish_now(&mut self, id: u64, outcome: Outcome, detail: &'static str) {
        if let Some(p) = self.pending.remove(&id) {
            self.completed.push(OpResult {
                id,
                from: p.req.from,
                kind: p.req.op.kind(),
                key: p.req.op.key(),
                outcome,
                value: None,
                detail,
                region: None,
                executed_at: None,
                attempts: p.attempt,
                forwarded: p.forwarded,
                session_wait_us: p.waited,
                start_us: p.start,
                end_us: self.now,
                token: p.token,
                write: None,
            });
        }
    }

    /// The region sends its answer back to the client.
    #[allow(clippy::too_many_arguments)]
    fn reply(
        &mut self,
        id: u64,
        region: usize,
        outcome: Outcome,
        value: Option<String>,
        detail: &'static str,
        retryable: bool,
        write: Option<(usize, u64)>,
    ) {
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        p.awaiting = Await::Reply;
        p.outcome = outcome;
        p.value = value;
        p.detail = detail;
        p.retryable = retryable;
        p.write = write;
        if let Some((r, s)) = write {
            p.token.observe(r, s);
        }
        if p.executed_at.is_none() {
            p.executed_at = Some(region);
        }
        let loc = p.req.from;
        self.stats.served[region] += 1;
        let t = self.net.client_trip(loc, region);
        self.at(self.now + t, Ev::ClientReply(id));
    }

    fn client_reply(&mut self, id: u64) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        if p.awaiting != Await::Reply {
            return;
        }
        if p.retryable && p.req.pin.is_none() && p.attempt <= self.cfg.client_retries {
            let detail = p.detail;
            let outcome = p.outcome;
            self.retry_or_fail(id, outcome, detail, None);
            return;
        }
        let p = self.pending.remove(&id).expect("pending");
        self.completed.push(OpResult {
            id,
            from: p.req.from,
            kind: p.req.op.kind(),
            key: p.req.op.key(),
            outcome: p.outcome,
            value: p.value,
            detail: p.detail,
            region: Some(p.region),
            executed_at: p.executed_at,
            attempts: p.attempt,
            forwarded: p.forwarded,
            session_wait_us: p.waited,
            start_us: p.start,
            end_us: self.now,
            token: p.token,
            write: p.write,
        });
    }

    // ------------------------------------------------------------------
    // Inside a region
    // ------------------------------------------------------------------

    /// A worker slot: when the request finishes its service time, or
    /// `None` if it would wait longer than `max_queue_us` (shed).
    fn admit(&mut self, r: usize) -> Option<u64> {
        let service = self.cfg.service_us + self.rng.exp(self.cfg.service_jitter_us as f64) as u64;
        let now = self.now;
        let workers = &mut self.regions[r].workers;
        if workers.is_empty() {
            return Some(now + service);
        }
        let (i, free) = workers
            .iter()
            .copied()
            .enumerate()
            .min_by_key(|&(i, t)| (t, i))
            .expect("workers");
        let start = free.max(now);
        if start - now > self.cfg.max_queue_us {
            return None;
        }
        workers[i] = start + service;
        Some(start + service)
    }

    fn arrive(&mut self, id: u64, r: usize) {
        if !self.pending.contains_key(&id) {
            return;
        }
        if !self.regions[r].up {
            self.at(
                self.now + self.cfg.connect_timeout_us,
                Ev::ConnectFailed(id, r),
            );
            return;
        }
        match self.admit(r) {
            Some(t) => self.at(t, Ev::Exec(id, r)),
            None => {
                self.stats.shed += 1;
                self.reply(id, r, Outcome::Overloaded, None, "queue full", false, None);
            }
        }
    }

    fn exec(&mut self, id: u64, r: usize) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        if !self.regions[r].up {
            // The connection breaks: the client tries elsewhere.
            self.retry_or_fail(id, Outcome::Unavailable, "region failed", Some(r));
            return;
        }
        let op = p.req.op.clone();
        match &op {
            Op::Get { key } => self.read_or_wait(id, r, key),
            Op::Claim { name, user } => self.claim(id, r, name, user),
            _ => {
                let key = op.key();
                if self.cfg.strategy == Strategy::Home {
                    let g = self.dir.group(&group_of(&key));
                    if g.moving.is_some() {
                        self.reply(id, r, Outcome::Unavailable, None, "home moving", true, None);
                    } else if g.home != r {
                        self.forward(id, r, g.home);
                    } else {
                        let (o, v, w) = self.write_local(r, &op);
                        self.reply(id, r, o, v, "home", false, Some(w));
                    }
                } else {
                    let (o, v, w) = self.write_local(r, &op);
                    self.reply(id, r, o, v, "local", false, Some(w));
                }
            }
        }
    }

    fn forward(&mut self, id: u64, from: usize, to: usize) {
        let Some(p) = self.pending.get_mut(&id) else {
            return;
        };
        p.awaiting = Await::Forward;
        p.forwarded = true;
        p.executed_at = Some(to);
        let attempt = p.attempt;
        self.stats.forwards += 1;
        self.send(from, to, Msg::Fwd { req: id, attempt }, 64);
        self.at(
            self.now + self.cfg.forward_timeout_us,
            Ev::ForwardTimeout(id, attempt),
        );
    }

    fn forward_timeout(&mut self, id: u64, attempt: u32) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        if p.attempt != attempt || p.awaiting != Await::Forward {
            return;
        }
        let r = p.region;
        self.stats.forward_timeouts += 1;
        if !self.regions[r].up {
            self.retry_or_fail(id, Outcome::Unavailable, "region failed", Some(r));
        } else {
            self.reply(
                id,
                r,
                Outcome::Timeout,
                None,
                "forward timed out",
                false,
                None,
            );
        }
    }

    /// The forwarded request at the region that executes it.
    fn exec_fwd(&mut self, id: u64, r: usize, back: usize, attempt: u32) {
        if !self.regions[r].up {
            return;
        }
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        let op = p.req.op.clone();
        let token = p.token;
        let res = match &op {
            Op::Get { key } => {
                if self.regions[r].applied.dominates(&token) {
                    let (o, v, read) = self.read_local(r, key);
                    FwdRes {
                        outcome: o,
                        value: v,
                        detail: "session forward",
                        retryable: false,
                        write: None,
                        read,
                    }
                } else {
                    FwdRes {
                        outcome: Outcome::Unavailable,
                        value: None,
                        detail: "no region has the session's writes",
                        retryable: false,
                        write: None,
                        read: None,
                    }
                }
            }
            Op::Claim { name, user } => {
                let (o, v, w, d) = self.claim_local(r, name, user);
                FwdRes {
                    outcome: o,
                    value: v,
                    detail: d,
                    retryable: false,
                    write: w,
                    read: None,
                }
            }
            _ => {
                let g = self.dir.group(&group_of(&op.key()));
                if g.moving.is_some() {
                    FwdRes {
                        outcome: Outcome::Unavailable,
                        value: None,
                        detail: "home moving",
                        retryable: true,
                        write: None,
                        read: None,
                    }
                } else if g.home != r {
                    FwdRes {
                        outcome: Outcome::Unavailable,
                        value: None,
                        detail: "stale route",
                        retryable: true,
                        write: None,
                        read: None,
                    }
                } else {
                    let (o, v, w) = self.write_local(r, &op);
                    FwdRes {
                        outcome: o,
                        value: v,
                        detail: "forwarded to home",
                        retryable: false,
                        write: Some(w),
                        read: None,
                    }
                }
            }
        };
        self.send(
            r,
            back,
            Msg::FwdReply {
                req: id,
                attempt,
                res,
            },
            96,
        );
    }

    fn read_local(&self, r: usize, key: &str) -> (Outcome, Option<String>, Option<(usize, u64)>) {
        match self.regions[r].store.get(key) {
            Some(Record::Reg(g)) => match &g.value {
                Some(v) => (
                    Outcome::Ok,
                    Some(v.clone()),
                    Some((g.ts.region as usize, g.seq)),
                ),
                None => (Outcome::NotFound, None, Some((g.ts.region as usize, g.seq))),
            },
            Some(rec) => (Outcome::Ok, rec.display(), None),
            None => (Outcome::NotFound, None, None),
        }
    }

    fn serve_read(&mut self, id: u64, r: usize, key: &str) {
        let (o, v, read) = self.read_local(r, key);
        if let (Some(p), Some((rr, s))) = (self.pending.get_mut(&id), read) {
            p.token.observe(rr, s);
        }
        self.reply(id, r, o, v, "local read", false, None);
    }

    fn read_or_wait(&mut self, id: u64, r: usize, key: &str) {
        let token = self.pending[&id].token;
        if self.regions[r].applied.dominates(&token) {
            self.serve_read(id, r, key);
            return;
        }
        self.stats.session_waits += 1;
        if self.cfg.session_wait_us == 0 {
            self.session_forward(id, r);
            return;
        }
        let p = self.pending.get_mut(&id).expect("pending");
        p.awaiting = Await::Session;
        p.wait_since = self.now;
        let attempt = p.attempt;
        self.regions[r].waiting.push(id);
        self.at(
            self.now + self.cfg.session_wait_us,
            Ev::SessionWait(id, attempt),
        );
    }

    fn session_forward(&mut self, id: u64, r: usize) {
        let token = self.pending[&id].token;
        // Prefer the nearest reachable region that has already applied
        // everything in the token (it learns that from replication acks);
        // otherwise the region that wrote what is missing, which always
        // has its own writes.
        let caught_up = (0..N)
            .filter(|&x| {
                x != r
                    && self.regions[x].up
                    && self.net.connected(r, x)
                    && self.regions[x].applied.dominates(&token)
            })
            .min_by_key(|&x| REGION_ONE_WAY_US[r][x]);
        let missing = self.regions[r].applied.missing_from(&token);
        let target = caught_up
            .or_else(|| {
                missing
                    .iter()
                    .copied()
                    .min_by_key(|&m| REGION_ONE_WAY_US[r][m])
            })
            .unwrap_or(r);
        self.stats.session_forwards += 1;
        self.forward(id, r, target);
    }

    fn session_timeout(&mut self, id: u64, attempt: u32) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        if p.attempt != attempt || p.awaiting != Await::Session {
            return;
        }
        let r = p.region;
        self.regions[r].waiting.retain(|&w| w != id);
        let p = self.pending.get_mut(&id).expect("pending");
        p.waited += self.now - p.wait_since;
        if !self.regions[r].up {
            self.retry_or_fail(id, Outcome::Unavailable, "region failed", Some(r));
        } else {
            self.session_forward(id, r);
        }
    }

    fn wake_waiting(&mut self, r: usize) {
        if self.regions[r].waiting.is_empty() {
            return;
        }
        let applied = self.regions[r].applied;
        let ready: Vec<u64> = self.regions[r]
            .waiting
            .iter()
            .copied()
            .filter(|id| {
                self.pending
                    .get(id)
                    .is_some_and(|p| p.awaiting == Await::Session && applied.dominates(&p.token))
            })
            .collect();
        if ready.is_empty() {
            return;
        }
        self.regions[r].waiting.retain(|id| !ready.contains(id));
        for id in ready {
            let p = self.pending.get_mut(&id).expect("pending");
            p.waited += self.now - p.wait_since;
            let key = p.req.op.key();
            self.serve_read(id, r, &key);
        }
    }

    /// Apply a write in region `r` and append it to the log.
    fn write_local(&mut self, r: usize, op: &Op) -> (Outcome, Option<String>, (usize, u64)) {
        let strategy = self.cfg.strategy;
        let now = self.now;
        let reg = &mut self.regions[r];
        let seq = reg.log_end + 1;
        let key = op.key();
        let ts = reg.clock.tick(now);
        let cur = reg.store.get(&key).cloned();
        let cur_num = |c: &Option<Record>| -> i64 {
            match c {
                Some(Record::Reg(g)) => {
                    g.value.as_deref().and_then(|v| v.parse().ok()).unwrap_or(0)
                }
                _ => 0,
            }
        };
        let cur_list = |c: &Option<Record>| -> BTreeSet<String> {
            match c {
                Some(Record::Reg(g)) => g
                    .value
                    .as_deref()
                    .unwrap_or("")
                    .split(',')
                    .filter(|s| !s.is_empty())
                    .map(String::from)
                    .collect(),
                _ => BTreeSet::new(),
            }
        };
        let mk = |v: String| {
            Record::Reg(Reg {
                value: Some(v),
                ts,
                seq,
            })
        };
        let rec = match (op, strategy) {
            (Op::Put { value, .. }, _) => mk(value.clone()),
            (Op::Claim { user, .. }, _) => mk(user.clone()),
            (Op::Incr { by, .. }, Strategy::Crdt) => {
                let mut c = match cur {
                    Some(Record::Counter(c)) => c,
                    _ => PnCounter::default(),
                };
                c.add(r, *by);
                Record::Counter(c)
            }
            (Op::Incr { by, .. }, _) => mk((cur_num(&cur) + by).to_string()),
            (Op::SetAdd { elem, .. }, Strategy::Crdt) => {
                let mut s = match cur {
                    Some(Record::Set(s)) => s,
                    _ => OrSet::default(),
                };
                s.add(elem, (r as u8, seq));
                Record::Set(s)
            }
            (Op::SetRemove { elem, .. }, Strategy::Crdt) => {
                let mut s = match cur {
                    Some(Record::Set(s)) => s,
                    _ => OrSet::default(),
                };
                s.remove(elem);
                Record::Set(s)
            }
            (Op::SetAdd { elem, .. }, _) => {
                let mut l = cur_list(&cur);
                l.insert(elem.clone());
                mk(l.into_iter().collect::<Vec<_>>().join(","))
            }
            (Op::SetRemove { elem, .. }, _) => {
                let mut l = cur_list(&cur);
                l.remove(elem);
                mk(l.into_iter().collect::<Vec<_>>().join(","))
            }
            (Op::Get { .. }, _) => unreachable!("a read is not a write"),
        };
        let m = reg.store.merge(&key, &rec);
        if m.lww_discarded {
            // A skewed physical clock: the region's own newer write lost to
            // a stored value with a larger timestamp.
            self.stats.lww_discards += 1;
        }
        let reg = &mut self.regions[r];
        reg.log.push_back(Entry {
            seq,
            key: key.clone(),
            rec: rec.clone(),
            commit_us: now,
        });
        reg.log_end = seq;
        reg.applied.0[r] = seq;
        let shown = reg.store.get(&key).and_then(|x| x.display());
        let shown = match op {
            Op::Put { value, .. } => Some(value.clone()),
            _ => shown,
        };
        (Outcome::Ok, shown, (r, seq))
    }

    // ------------------------------------------------------------------
    // Usernames
    // ------------------------------------------------------------------

    fn unique_home(&self, name: &str) -> usize {
        self.cfg
            .unique_home
            .unwrap_or_else(|| default_home(&format!("uname:{name}")))
    }

    fn owner_of(&self, r: usize, name: &str) -> Option<String> {
        match self.regions[r].store.get(&format!("uname:{name}")) {
            Some(Record::Reg(g)) => g.value.clone(),
            _ => None,
        }
    }

    /// Check and claim in region `r` alone.
    fn claim_local(
        &mut self,
        r: usize,
        name: &str,
        user: &str,
    ) -> (Outcome, Option<String>, Option<(usize, u64)>, &'static str) {
        match self.owner_of(r, name) {
            Some(owner) if owner != user => (Outcome::Conflict, Some(owner), None, "taken"),
            Some(owner) => (Outcome::Ok, Some(owner), None, "already yours"),
            None => {
                let op = Op::Claim {
                    name: name.to_string(),
                    user: user.to_string(),
                };
                let (o, v, w) = self.write_local(r, &op);
                (o, v, Some(w), "claimed")
            }
        }
    }

    fn claim(&mut self, id: u64, r: usize, name: &str, user: &str) {
        match self.cfg.unique {
            UniqueMode::Local => {
                let (o, v, w, d) = self.claim_local(r, name, user);
                self.reply(id, r, o, v, d, false, w);
            }
            UniqueMode::SingleHome => {
                let home = self.unique_home(name);
                if home == r {
                    let (o, v, w, d) = self.claim_local(r, name, user);
                    self.reply(id, r, o, v, d, false, w);
                } else {
                    self.forward(id, r, home);
                }
            }
            UniqueMode::Majority => {
                if let Some(owner) = self.owner_of(r, name) {
                    let ok = owner == user;
                    let o = if ok { Outcome::Ok } else { Outcome::Conflict };
                    let d = if ok { "already yours" } else { "taken" };
                    self.reply(id, r, o, Some(owner), d, false, None);
                    return;
                }
                let p = self.pending.get_mut(&id).expect("pending");
                p.awaiting = Await::Claim;
                p.grants = 0;
                p.denies = 0;
                p.taken = false;
                p.granted_by.clear();
                let attempt = p.attempt;
                let own = self.vote(r, name, user, id, attempt);
                self.record_vote(id, attempt, r, own, name);
                for peer in (0..N).filter(|&x| x != r) {
                    self.send(r, peer, Msg::Reserve { req: id, attempt }, 64);
                }
                self.at(
                    self.now + self.cfg.forward_timeout_us,
                    Ev::ClaimTimeout(id, attempt),
                );
            }
        }
    }

    /// An acceptor's answer to a reservation.
    fn vote(&mut self, r: usize, name: &str, user: &str, req: u64, attempt: u32) -> VoteRes {
        if let Some(owner) = self.owner_of(r, name) {
            return if owner == user {
                VoteRes::Grant
            } else {
                VoteRes::DenyTaken
            };
        }
        let reg = &mut self.regions[r];
        if reg.released.contains(&(req, attempt)) {
            return VoteRes::DenyReserved;
        }
        match reg.reservations.get(name) {
            Some((u, _, _)) if u != user => VoteRes::DenyReserved,
            _ => {
                reg.reservations
                    .insert(name.to_string(), (user.to_string(), req, attempt));
                VoteRes::Grant
            }
        }
    }

    fn record_vote(&mut self, id: u64, attempt: u32, voter: usize, res: VoteRes, vote_name: &str) {
        let live = self
            .pending
            .get(&id)
            .is_some_and(|p| p.attempt == attempt && p.awaiting == Await::Claim);
        if !live {
            // A late grant for a round that is over: give it back unless
            // that round committed.
            if res == VoteRes::Grant && !self.committed_claims.contains(&id) {
                self.release(id, attempt, voter, voter, vote_name);
            }
            return;
        }
        let p = self.pending.get_mut(&id).expect("pending");
        match res {
            VoteRes::Grant => {
                p.grants += 1;
                p.granted_by.push(voter);
            }
            VoteRes::DenyTaken => {
                p.denies += 1;
                p.taken = true;
            }
            VoteRes::DenyReserved => p.denies += 1,
        }
        let (grants, denies, taken, r) = (p.grants, p.denies, p.taken, p.region);
        let Op::Claim { name, user } = p.req.op.clone() else {
            return;
        };
        let majority = (N / 2 + 1) as u32;
        if grants >= majority {
            self.committed_claims.insert(id);
            let op = Op::Claim {
                name,
                user: user.clone(),
            };
            let (o, v, w) = self.write_local(r, &op);
            self.reply(id, r, o, v, "claimed by majority", false, Some(w));
        } else if denies > (N as u32 - majority) {
            let granted =
                std::mem::take(&mut self.pending.get_mut(&id).expect("pending").granted_by);
            for g in granted {
                self.release(id, attempt, r, g, &name);
            }
            let detail = if taken { "taken" } else { "contended" };
            self.reply(id, r, Outcome::Conflict, None, detail, !taken, None);
        }
    }

    fn release(&mut self, id: u64, attempt: u32, from: usize, at: usize, name: &str) {
        if from == at {
            let reg = &mut self.regions[at];
            reg.released.insert((id, attempt));
            if reg
                .reservations
                .get(name)
                .is_some_and(|(_, q, a)| *q == id && *a == attempt)
            {
                reg.reservations.remove(name);
            }
        } else {
            self.send(
                from,
                at,
                Msg::Release {
                    req: id,
                    attempt,
                    name: name.to_string(),
                },
                64,
            );
        }
    }

    fn claim_timeout(&mut self, id: u64, attempt: u32) {
        let Some(p) = self.pending.get(&id) else {
            return;
        };
        if p.attempt != attempt || p.awaiting != Await::Claim {
            return;
        }
        let r = p.region;
        let Op::Claim { name, .. } = p.req.op.clone() else {
            return;
        };
        for at in 0..N {
            self.release(id, attempt, r, at, &name);
        }
        if !self.regions[r].up {
            self.retry_or_fail(id, Outcome::Unavailable, "region failed", Some(r));
        } else {
            self.reply(
                id,
                r,
                Outcome::Timeout,
                None,
                "no majority in time",
                false,
                None,
            );
        }
    }

    // ------------------------------------------------------------------
    // Messages between regions
    // ------------------------------------------------------------------

    fn send(&mut self, from: usize, to: usize, msg: Msg, bytes: u64) {
        if let Some(at) = self.net.send(self.now, from, to, bytes) {
            self.at(at, Ev::Deliver(from, to, msg));
        }
    }

    fn deliver(&mut self, from: usize, to: usize, msg: Msg) {
        if !self.regions[to].up {
            return;
        }
        match msg {
            Msg::Repl { origin, entries } => self.apply(to, origin, entries),
            Msg::Ack { origin, upto } => {
                let ps = &mut self.regions[to].peers[from];
                debug_assert_eq!(origin, to);
                if upto > ps.acked {
                    ps.acked = upto;
                    ps.progress_at = self.now;
                }
            }
            Msg::Fwd { req, attempt } => {
                if !self.pending.contains_key(&req) {
                    return;
                }
                match self.admit(to) {
                    Some(t) => self.at(t, Ev::ExecFwd(req, to, from, attempt)),
                    None => {
                        self.stats.shed += 1;
                        let res = FwdRes {
                            outcome: Outcome::Overloaded,
                            value: None,
                            detail: "home queue full",
                            retryable: false,
                            write: None,
                            read: None,
                        };
                        self.send(to, from, Msg::FwdReply { req, attempt, res }, 64);
                    }
                }
            }
            Msg::FwdReply { req, attempt, res } => {
                let Some(p) = self.pending.get_mut(&req) else {
                    return;
                };
                if p.attempt != attempt || p.awaiting != Await::Forward {
                    return;
                }
                if let Some((r, s)) = res.read {
                    p.token.observe(r, s);
                }
                self.reply(
                    req,
                    to,
                    res.outcome,
                    res.value,
                    res.detail,
                    res.retryable,
                    res.write,
                );
            }
            Msg::Reserve { req, attempt } => {
                let Some(Op::Claim { name, user }) =
                    self.pending.get(&req).map(|p| p.req.op.clone())
                else {
                    return;
                };
                let res = self.vote(to, &name, &user, req, attempt);
                self.send(
                    to,
                    from,
                    Msg::Vote {
                        req,
                        attempt,
                        res,
                        name,
                    },
                    48,
                );
            }
            Msg::Vote {
                req,
                attempt,
                res,
                name,
            } => self.record_vote(req, attempt, from, res, &name),
            Msg::Release { req, attempt, name } => self.release(req, attempt, to, to, &name),
        }
    }

    fn apply(&mut self, r: usize, origin: usize, entries: Vec<Entry>) {
        let now = self.now;
        for e in entries {
            let applied = self.regions[r].applied.0[origin];
            if e.seq <= applied {
                self.stats.dup_entries += 1;
                continue;
            }
            if e.seq > applied + 1 {
                self.stats.gap_entries += 1;
                continue;
            }
            if self.dir.is_fenced(&e.key, origin, e.seq) {
                self.stats.fenced += 1;
            } else {
                let reg = &mut self.regions[r];
                if let Record::Reg(g) = &e.rec {
                    reg.clock.observe(now, g.ts);
                }
                let m = reg.store.merge(&e.key, &e.rec);
                if m.lww_discarded {
                    self.stats.lww_discards += 1;
                }
            }
            self.stats.lag.observe(now.saturating_sub(e.commit_us));
            self.regions[r].applied.0[origin] = e.seq;
        }
        let upto = self.regions[r].applied.0[origin];
        self.send(r, origin, Msg::Ack { origin, upto }, 32);
        self.wake_waiting(r);
        self.check_moves();
    }

    /// Ship every region's log to its peers (one tick).
    fn ship(&mut self) {
        let now = self.now;
        for s in 0..N {
            if !self.regions[s].up {
                continue;
            }
            for p in 0..N {
                if p == s {
                    continue;
                }
                // A peer that needs entries already dropped from the log
                // can only be repaired by anti-entropy.
                if self.regions[s].peers[p].acked + 1 < self.regions[s].log_first {
                    if self.regions[p].up && self.net.connected(s, p) {
                        self.note(format!(
                            "{} log truncated past {}: anti-entropy",
                            rname(s),
                            rname(p)
                        ));
                        self.anti_entropy(s, p);
                    } else {
                        continue;
                    }
                }
                let reg = &mut self.regions[s];
                let ps = &mut reg.peers[p];
                if ps.sent_upto < ps.acked {
                    ps.sent_upto = ps.acked;
                }
                if ps.acked < ps.sent_upto && now - ps.progress_at >= self.cfg.retransmit_us {
                    self.stats.retransmits += ps.sent_upto - ps.acked;
                    ps.sent_upto = ps.acked;
                    ps.progress_at = now;
                }
                let backlog = reg.log_end - ps.acked;
                let mb = &mut self.stats.max_backlog[s][p];
                *mb = (*mb).max(backlog);
                if ps.sent_upto >= reg.log_end || ps.sent_upto - ps.acked >= self.cfg.window {
                    continue;
                }
                let room = (self.cfg.window - (ps.sent_upto - ps.acked)) as usize;
                let n = ((reg.log_end - ps.sent_upto) as usize)
                    .min(self.cfg.max_batch)
                    .min(room);
                let first = (ps.sent_upto + 1 - reg.log_first) as usize;
                let entries: Vec<Entry> = reg.log.range(first..first + n).cloned().collect();
                if ps.acked == ps.sent_upto {
                    ps.progress_at = now;
                }
                ps.sent_upto += n as u64;
                let bytes: u64 = entries.iter().map(Entry::bytes).sum::<u64>() + 40;
                self.stats.repl_batches += 1;
                self.stats.repl_entries += n as u64;
                self.send(s, p, Msg::Repl { origin: s, entries }, bytes);
            }
            self.trim_log(s);
        }
        for r in 0..N {
            if let Some(t) = self.regions[r].recovered_at {
                if self.ready(r) {
                    self.regions[r].recovered_at = None;
                    self.stats.catch_ups.push((r, now - t));
                    self.note(format!(
                        "{} caught up after {} ms",
                        rname(r),
                        (now - t) / 1000
                    ));
                }
            }
        }
    }

    fn trim_log(&mut self, s: usize) {
        let reg = &mut self.regions[s];
        let min_acked = (0..N)
            .filter(|&p| p != s)
            .map(|p| reg.peers[p].acked)
            .min()
            .unwrap_or(reg.log_end);
        while reg.log_first <= min_acked && !reg.log.is_empty() {
            reg.log.pop_front();
            reg.log_first += 1;
        }
        while reg.log.len() > self.cfg.log_cap {
            reg.log.pop_front();
            reg.log_first += 1;
        }
    }

    fn probe(&mut self) {
        for r in 0..N {
            let healthy = self.router.health(r).healthy;
            let ok = self.regions[r].up && (healthy || !self.cfg.gate_failback || self.ready(r));
            if let Some(state) = self.router.probe(r, ok, self.now) {
                let s = if state { "healthy" } else { "unhealthy" };
                self.note(format!("health check: {} {}", rname(r), s));
                if state {
                    self.regions[r].failed_over = false;
                }
            }
        }
        if self.cfg.strategy != Strategy::Home {
            return;
        }
        let Some(after) = self.cfg.failover_after_us else {
            return;
        };
        for r in 0..N {
            let h = self.router.health(r);
            if !h.healthy && !self.regions[r].failed_over && self.now - h.since_us >= after {
                self.failover_home(r);
            }
        }
    }

    /// Fail every group homed in dead region `r` over to the nearest
    /// healthy region, fencing the writes it had not shipped.
    pub fn failover_home(&mut self, r: usize) -> Option<FailoverReport> {
        let to = (0..N)
            .filter(|&x| x != r && self.router.in_rotation(x))
            .min_by_key(|&x| REGION_ONE_WAY_US[r][x])?;
        self.regions[r].failed_over = true;
        let mut groups: Vec<String> = self.dir.groups_at(r);
        for i in 0..SHARDS {
            let g = format!("shard:{i}");
            if self.dir.group(&g).home == r && !groups.contains(&g) {
                groups.push(g);
            }
        }
        let fence = self.regions[to].applied.0[r];
        let gset: BTreeSet<&String> = groups.iter().collect();
        let mut void = 0;
        let mut oldest = None;
        for e in self.regions[r].log.iter().filter(|e| e.seq > fence) {
            if gset.contains(&group_of(&e.key)) {
                void += 1;
                oldest.get_or_insert(e.commit_us);
            }
        }
        let last = self.regions[r].log_end;
        for g in &groups {
            self.dir.fence(g, r, fence, last);
            self.dir.flip(g, to);
        }
        let crashed = self.regions[r].crashed_at.unwrap_or(self.now);
        let rep = FailoverReport {
            region: r,
            to,
            at_us: self.now,
            groups: groups.len() as u64,
            void_writes: void,
            rpo_us: oldest.map_or(0, |t| crashed.saturating_sub(t)),
        };
        self.stats.failovers.push(rep);
        self.note(format!(
            "failover: {} groups of {} now homed in {} ({} acknowledged writes fenced)",
            groups.len(),
            rname(r),
            rname(to),
            void
        ));
        Some(rep)
    }

    /// Anti-entropy between `a` and `b`: compare Merkle trees, swap the
    /// records of differing buckets, then both know everything the other
    /// had (their applied vectors merge).
    pub fn anti_entropy(&mut self, a: usize, b: usize) -> AeReport {
        let depth = self.cfg.merkle_depth;
        let ta = MerkleTree::build(&self.regions[a].store, depth);
        let tb = MerkleTree::build(&self.regions[b].store, depth);
        let d = ta.diff(&tb);
        let differing = self.regions[a]
            .store
            .differing_keys(&self.regions[b].store)
            .len() as u64;
        let buckets: BTreeSet<usize> = d.buckets.iter().copied().collect();
        let pick = |s: &Store| -> Vec<(String, Record)> {
            s.iter()
                .filter(|(k, _)| buckets.contains(&bucket(k, depth)))
                .map(|(k, r)| (k.clone(), r.clone()))
                .collect()
        };
        let from_a = pick(&self.regions[a].store);
        let from_b = pick(&self.regions[b].store);
        let now = self.now;
        for (dst, recs) in [(b, &from_a), (a, &from_b)] {
            for (k, rec) in recs.iter() {
                if let Record::Reg(g) = rec {
                    if self.dir.is_fenced(k, g.ts.region as usize, g.seq) {
                        continue;
                    }
                    self.regions[dst].clock.observe(now, g.ts);
                }
                self.regions[dst].store.merge(k, rec);
            }
        }
        let (va, vb) = (self.regions[a].applied, self.regions[b].applied);
        for x in 0..N {
            if x != a {
                self.regions[a].applied.0[x] = va.0[x].max(vb.0[x]);
            }
            if x != b {
                self.regions[b].applied.0[x] = va.0[x].max(vb.0[x]);
            }
        }
        for (s, p) in [(a, b), (b, a)] {
            let got = self.regions[p].applied.0[s];
            let ps = &mut self.regions[s].peers[p];
            ps.acked = ps.acked.max(got);
            ps.sent_upto = ps.sent_upto.max(ps.acked);
            ps.progress_at = now;
        }
        let rep = AeReport {
            comparisons: d.comparisons,
            round_trips: d.round_trips,
            buckets: d.buckets.len() as u64,
            keys_sent: (from_a.len() + from_b.len()) as u64,
            keys_differing: differing,
            keys_total: (self.regions[a].store.len() + self.regions[b].store.len()) as u64,
            duration_us: d.round_trips as u64 * self.net.rtt_us(a, b),
        };
        let t = &mut self.stats.ae_total;
        self.stats.ae_runs += 1;
        t.comparisons += rep.comparisons;
        t.round_trips += rep.round_trips;
        t.buckets += rep.buckets;
        t.keys_sent += rep.keys_sent;
        t.keys_differing += rep.keys_differing;
        t.keys_total += rep.keys_total;
        t.duration_us += rep.duration_us;
        self.wake_waiting(a);
        self.wake_waiting(b);
        self.check_moves();
        rep
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn put(k: &str, v: &str) -> Op {
        Op::Put {
            key: k.into(),
            value: v.into(),
        }
    }

    fn get(k: &str) -> Op {
        Op::Get { key: k.into() }
    }

    fn incr(k: &str) -> Op {
        Op::Incr {
            key: k.into(),
            by: 1,
        }
    }

    #[test]
    fn a_local_write_is_fast_and_replicates_to_every_region() {
        let mut g = Geo::new(Config::lesson(Strategy::Lww));
        let r = g.call(Request::new(1, put("k", "v1")));
        assert_eq!(
            (r.outcome, r.region, r.write),
            (Outcome::Ok, Some(1), Some((1, 1)))
        );
        assert!(r.is_local());
        assert!(r.latency_us() < 20_000, "{}", r.latency_us());
        assert_eq!(g.value(0, "k"), None, "not replicated yet");
        g.advance(200_000);
        for x in 0..N {
            assert_eq!(g.value(x, "k").as_deref(), Some("v1"));
        }
        assert_eq!(g.backlog(1, 0), 0);
        assert_eq!(g.log_len(1), 0, "acknowledged everywhere: trimmed");
        assert!(g.converged());
        let lag = g.stats().lag.percentiles();
        assert!(lag.0 >= 40_000 && lag.2 < 75_000, "{lag:?}");
    }

    #[test]
    fn concurrent_increments_lose_updates_under_lww_but_not_crdt_or_home() {
        let mut lost = Vec::new();
        for s in [Strategy::Lww, Strategy::Crdt, Strategy::Home] {
            let mut g = Geo::new(Config::lesson(s));
            for loc in 0..N {
                g.submit(Request::new(loc, incr("post:1:likes")));
            }
            g.advance(2_000_000);
            assert_eq!(g.take_completed().len(), 3);
            assert!(g.converged(), "{s:?}");
            let v: i64 = g.value(0, "post:1:likes").unwrap().parse().unwrap();
            lost.push(3 - v);
        }
        assert_eq!(lost, vec![2, 0, 0]);
    }

    #[test]
    fn home_strategy_forwards_and_refuses_on_partition() {
        let mut g = Geo::new(Config::lesson(Strategy::Home));
        g.assign_home("user:7", 2);
        let r = g.call(Request::new(0, put("user:7:name", "x")));
        assert!(r.forwarded && r.executed_at == Some(2));
        assert!(r.latency_us() > 190_000, "{}", r.latency_us());
        g.partition(&[0], &[1, 2]);
        let r = g.call(Request::new(0, put("user:7:name", "y")));
        assert_eq!(
            (r.outcome, r.detail),
            (Outcome::Timeout, "forward timed out")
        );
    }

    #[test]
    fn session_token_waits_for_replication() {
        let mut g = Geo::new(Config::lesson(Strategy::Lww));
        let w = g.call(Request::new(1, put("user:1:bio", "new")).pinned(1));
        let stale = g.call(Request::new(2, get("user:1:bio")).pinned(2));
        assert_eq!(stale.outcome, Outcome::NotFound, "no token: stale");
        let fresh = g.call(
            Request::new(2, get("user:1:bio"))
                .pinned(2)
                .with_token(w.token),
        );
        assert_eq!(fresh.value.as_deref(), Some("new"));
        assert!(fresh.session_wait_us > 0);
    }

    #[test]
    fn majority_claims_never_double_book() {
        let mut g = Geo::new(Config::lesson(Strategy::Crdt));
        let a = g.submit(Request::new(
            0,
            Op::Claim {
                name: "neo".into(),
                user: "u0".into(),
            },
        ));
        let b = g.submit(Request::new(
            2,
            Op::Claim {
                name: "neo".into(),
                user: "u2".into(),
            },
        ));
        g.advance(3_000_000);
        let done = g.take_completed();
        let ok: Vec<u64> = done
            .iter()
            .filter(|r| r.outcome == Outcome::Ok)
            .map(|r| r.id)
            .collect();
        assert_eq!(ok.len(), 1, "{done:?}");
        assert!(ok[0] == a || ok[0] == b);
        let owner = g.value(1, "uname:neo");
        assert!(owner.is_some());
        assert!(g.converged());
    }

    #[test]
    fn crash_reroutes_after_detection_and_failback_waits_for_catch_up() {
        let mut g = Geo::new(Config::lesson(Strategy::Crdt));
        g.advance(1_000);
        g.crash(2);
        let r = g.call(Request::new(2, put("k", "v")));
        assert_eq!(r.outcome, Outcome::Ok);
        assert_eq!(r.attempts, 2, "connection failed, retried elsewhere");
        assert_eq!(r.region, Some(1));
        g.advance(4_000_000);
        assert!(!g.router().health(2).healthy);
        for i in 0..50 {
            g.call(Request::new(1, put(&format!("k{i}"), "v")));
        }
        g.recover(2);
        g.advance(5_000_000);
        assert!(g.router().health(2).healthy);
        assert_eq!(g.stats().catch_ups.len(), 1);
        assert!(g.converged());
    }

    #[test]
    fn loss_is_survived_by_retransmission() {
        let mut g = Geo::new(Config::lesson(Strategy::Crdt));
        g.net_mut().set_loss(0, 1, 0.3);
        for i in 0..200 {
            g.submit(Request::new(i % 3, incr("c")));
            g.advance(2_000);
        }
        g.advance(10_000_000);
        assert!(g.converged());
        assert_eq!(g.value(1, "c").as_deref(), Some("200"));
        assert!(g.stats().retransmits > 0);
        assert!(g.net().dropped > 0);
    }

    #[test]
    fn strategy_and_mode_names_round_trip() {
        for s in [Strategy::Lww, Strategy::Crdt, Strategy::Home] {
            assert_eq!(Strategy::parse(s.as_str()), Some(s));
        }
        for m in [
            UniqueMode::Local,
            UniqueMode::SingleHome,
            UniqueMode::Majority,
        ] {
            assert_eq!(UniqueMode::parse(m.as_str()), Some(m));
        }
        assert_eq!(Strategy::parse("x"), None);
        assert_eq!(UniqueMode::parse("x"), None);
        assert_eq!(Outcome::Timeout.http_status(), 504);
        assert!(Outcome::Conflict.answered() && !Outcome::Overloaded.answered());
    }
}
