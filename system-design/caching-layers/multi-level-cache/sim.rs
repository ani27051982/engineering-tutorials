//! The `make load-test` simulation: a fleet of application instances with
//! their near caches, one L2 cluster and one database, on a virtual clock.
//!
//! The workload ([`Workload`], [`generate`]) is generated once from a seed
//! and replayed against every configuration, so the configurations see
//! exactly the same requests and the numbers are the same on every
//! machine:
//!
//! * `instances` x `rate_per_instance` requests per second, Poisson
//!   arrivals, each on a random instance;
//! * reads of Zipf-distributed keys over the catalog, plus a share of
//!   uniformly random reads over the whole catalog (a crawler: keys read
//!   once, the traffic that pollutes an LRU), plus a share of reads of ids
//!   that do not exist (a broken client: negative caching);
//! * writes of Zipf-distributed keys (hot items change most often).
//!
//! The simulation drives the real [`NearCache`], [`L2Cluster`],
//! [`Database`] and [`Bus`]; only time and latency are modelled:
//!
//! * an L1 lookup costs `l1_us`;
//! * each L2 round trip costs `l2_rtt_base_us` plus an exponential tail;
//!   a request to a dead node that the client has not detected yet costs
//!   `l2_timeout_us`;
//! * the database is `db_servers` connections serving one query each, in
//!   order (an M/G/c queue): when it is overloaded, queries wait, so its
//!   latency climbs, which is what makes overload feed itself;
//! * an invalidation reaches each subscriber after the bus delay, or never.
//!
//! A read is **stale** if it returns an older version than the newest one
//! committed before the read arrived; its stale age is how long ago the
//! first newer version was committed.
//!
//! Author: Animesh Kumar Dubey

use crate::bus::{Bus, BusConfig, Invalidation};
use crate::db::Database;
use crate::l1::{L1Config, NearCache, Policy, PutOutcome};
use crate::l2::{L2Cluster, L2Config};
use crate::metrics::Histogram;
use crate::rng::{round_to, IdMap, SplitMix64, Zipf};
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// The modelled traffic.
#[derive(Debug, Clone)]
pub struct Workload {
    /// Application instances.
    pub instances: usize,
    /// Requests (reads and writes) per second per instance.
    pub rate_per_instance: f64,
    /// Length of the run.
    pub duration_ms: u64,
    /// Items `1..=catalog` exist.
    pub catalog: u64,
    /// Zipf exponent of the popular reads and of the writes.
    pub zipf_s: f64,
    /// Share of requests that are crawler reads (uniform over the catalog).
    pub crawler_share: f64,
    /// Share of requests that read an id that does not exist.
    pub missing_share: f64,
    /// How many distinct missing ids are asked for (just above the catalog).
    pub missing_ids: u64,
    /// Share of requests that are writes.
    pub write_share: f64,
    /// Writes pick uniformly among items `1..=write_keys` (edits go to
    /// popular items, but not in proportion to their reads).
    pub write_keys: u64,
    /// Bytes per cached value.
    pub value_bytes: u32,
    /// Seed of the request sequence.
    pub seed: u64,
}

/// The workload of `make load-test`: 50 instances x 400 requests/s for
/// 30 s over 200,000 items.
pub fn standard_workload() -> Workload {
    Workload {
        instances: 50,
        rate_per_instance: 1_000.0,
        duration_ms: 20_000,
        catalog: 100_000,
        zipf_s: 1.0,
        crawler_share: 0.05,
        missing_share: 0.01,
        missing_ids: 1_000,
        write_share: 0.002,
        write_keys: 10_000,
        value_bytes: 1_024,
        seed: 42,
    }
}

/// One request.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Op {
    /// Arrival time, microseconds.
    pub t_us: u64,
    /// Instance it arrives at.
    pub instance: u16,
    /// Item id.
    pub key: u64,
    /// A write (otherwise a read).
    pub write: bool,
}

/// The request sequence of `w`, in time order.
pub fn generate(w: &Workload) -> Vec<Op> {
    let mut rng = SplitMix64::new(w.seed);
    let zipf = Zipf::new(w.catalog as usize, w.zipf_s);
    let total_rate = w.instances as f64 * w.rate_per_instance;
    let mean_gap_us = 1e6 / total_rate;
    let end = w.duration_ms as f64 * 1000.0;
    let mut ops = Vec::with_capacity((total_rate * w.duration_ms as f64 / 1000.0 * 1.05) as usize);
    let mut t = 0.0;
    loop {
        t += rng.exp(mean_gap_us);
        if t >= end {
            break;
        }
        let instance = rng.below(w.instances as u64) as u16;
        let u = rng.next_f64();
        let (key, write) = if u < w.write_share {
            (1 + rng.below(w.write_keys.min(w.catalog)), true)
        } else if u < w.write_share + w.missing_share {
            (w.catalog + 1 + rng.below(w.missing_ids), false)
        } else if u < w.write_share + w.missing_share + w.crawler_share {
            (1 + rng.below(w.catalog), false)
        } else {
            (zipf.sample(&mut rng), false)
        };
        ops.push(Op {
            t_us: t as u64,
            instance,
            key,
            write,
        });
    }
    ops
}

/// The reads of `ops` as `(instance, key)`, in time order.
pub fn read_trace(ops: &[Op]) -> Vec<(u16, u64)> {
    ops.iter()
        .filter(|o| !o.write)
        .map(|o| (o.instance, o.key))
        .collect()
}

/// The modelled latencies and the database's size.
#[derive(Debug, Clone)]
pub struct Latency {
    /// One L1 lookup.
    pub l1_us: u64,
    /// Fixed part of an L2 round trip.
    pub l2_rtt_base_us: u64,
    /// Mean of the exponential tail of an L2 round trip.
    pub l2_rtt_mean_extra_us: f64,
    /// Time a request to a dead (undetected) L2 node waits before giving up.
    pub l2_timeout_us: u64,
    /// Database connections (queries served at once).
    pub db_servers: usize,
    /// Fixed part of a database query.
    pub db_base_us: u64,
    /// Mean of the exponential tail of a database query.
    pub db_mean_extra_us: f64,
    /// The invalidation bus.
    pub bus: BusConfig,
    /// Seed of the latency draws.
    pub seed: u64,
}

impl Default for Latency {
    fn default() -> Self {
        Latency {
            l1_us: 2,
            l2_rtt_base_us: 250,
            l2_rtt_mean_extra_us: 150.0,
            l2_timeout_us: 20_000,
            db_servers: 24,
            db_base_us: 1_500,
            db_mean_extra_us: 1_000.0,
            bus: BusConfig::default(),
            seed: 7,
        }
    }
}

/// An L2 node that dies and comes back.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NodeFailure {
    /// The node.
    pub node: usize,
    /// When it dies.
    pub at_ms: u64,
    /// When it comes back (empty).
    pub recover_ms: u64,
}

/// One configuration of the fleet.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Name in the tables.
    pub name: String,
    /// The near cache of every instance (`None`: L2 only).
    pub l1: Option<L1Config>,
    /// The L2 cluster.
    pub l2: L2Config,
    /// One fetch per key per instance at a time.
    pub coalesce: bool,
    /// Publish invalidations on writes.
    pub invalidation: bool,
    /// The writer puts its write into its own L1.
    pub local_write_through: bool,
    /// The hottest ids loaded into L2 before the run (L2 is long-lived and
    /// warm; the L1s start cold, as after a deploy).
    pub prewarm_l2: u64,
    /// An L2 node failure during the run.
    pub failure: Option<NodeFailure>,
}

/// The near cache used by the standard configurations: 1,000 entries, a
/// 10 s TTL (+-10%), negative entries for 2 s.
pub fn standard_l1(policy: Policy) -> L1Config {
    L1Config {
        capacity: 1_000,
        policy,
        ttl_ms: 10_000,
        negative_ttl_ms: 2_000,
        jitter: 0.1,
        versioned: true,
        entry_overhead_bytes: 96,
        seed: 100,
    }
}

/// The L2 cluster used by the standard configurations: 6 nodes of 15,000
/// entries, 2 copies of each key, 5 min TTL (+-10%), negative entries 30 s.
pub fn standard_l2(replicas: usize) -> L2Config {
    L2Config {
        nodes: 6,
        capacity_per_node: 15_000,
        replicas,
        vnodes: 128,
        ttl_ms: 300_000,
        negative_ttl_ms: 30_000,
        jitter: 0.1,
        versioned: true,
        detect_ms: 500,
        flush_on_recover: true,
        seed: 2,
    }
}

fn config(name: &str, l1: Option<Policy>, replicas: usize) -> SimConfig {
    SimConfig {
        name: name.to_string(),
        l1: l1.map(standard_l1),
        l2: standard_l2(replicas),
        coalesce: true,
        invalidation: true,
        local_write_through: true,
        prewarm_l2: 40_000,
        failure: None,
    }
}

/// The configurations of `make load-test`.
pub fn standard_configs() -> Vec<SimConfig> {
    let mut ttl_only = config("L1 W-TinyLFU + L2, TTL only", Some(Policy::WTinyLfu), 2);
    ttl_only.invalidation = false;
    vec![
        config("L2 only", None, 2),
        config("L1 LRU + L2", Some(Policy::Lru), 2),
        config("L1 W-TinyLFU + L2", Some(Policy::WTinyLfu), 2),
        ttl_only,
    ]
}

/// The L2 node failure runs: the node that holds the hottest key dies at
/// 6 s and comes back empty at 14 s (a 20 s run).
pub fn failure_configs() -> Vec<SimConfig> {
    let hottest = crate::l2::Ring::with_nodes(6, 128)
        .primary(1)
        .expect("nodes");
    let failure = Some(NodeFailure {
        node: hottest,
        at_ms: 6_000,
        recover_ms: 14_000,
    });
    let mut a = config("L2 only, 1 copy, no coalescing", None, 1);
    a.coalesce = false;
    let b = config("L2 only, 1 copy, coalescing", None, 1);
    let c = config("L1 + L2, 1 copy, coalescing", Some(Policy::WTinyLfu), 1);
    // Same distinct capacity as the 1-copy runs: twice the memory per node.
    let mut d = config("L1 + L2, 2 copies, coalescing", Some(Policy::WTinyLfu), 2);
    d.l2.capacity_per_node *= 2;
    let mut v = vec![a, b, c, d];
    for c in &mut v {
        c.failure = failure;
    }
    v
}

/// The workload of the failure runs: the standard one, 20 s long.
pub fn failure_workload() -> Workload {
    Workload {
        duration_ms: 20_000,
        ..standard_workload()
    }
}

/// What one configuration did.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Configuration name.
    pub name: String,
    /// Reads.
    pub reads: u64,
    /// Writes.
    pub writes: u64,
    /// Reads answered by L1 (values and negative entries).
    pub l1_hits: u64,
    /// Reads that found nothing in L1 (0 without L1).
    pub l1_misses: u64,
    /// Reads that waited for another read's fetch on the same instance.
    pub coalesced: u64,
    /// L2 lookups (one per fetch).
    pub l2_lookups: u64,
    /// L2 lookups that hit.
    pub l2_hits: u64,
    /// Database reads.
    pub db_reads: u64,
    /// Network requests to L2 nodes (gets, sets, read repair, timeouts).
    pub l2_requests: u64,
    /// L2 requests that waited out a timeout on a dead node.
    pub l2_timeouts: u64,
    /// Read latency (microseconds): p50, p95, p99, max.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Largest read latency.
    pub max_us: u64,
    /// Stale reads.
    pub stale_reads: u64,
    /// Oldest stale read, ms.
    pub stale_max_ms: u64,
    /// 99th percentile stale age, ms (0 when there are none).
    pub stale_p99_ms: u64,
    /// Invalidations published.
    pub invalidations: u64,
    /// Deliveries lost.
    pub invalidations_lost: u64,
    /// Cache fills refused as older (L1 and L2).
    pub fills_rejected_older: u64,
    /// W-TinyLFU admissions refused.
    pub admission_rejected: u64,
    /// Mean L1 memory per instance at the end, bytes.
    pub l1_bytes_per_instance: u64,
    /// L2 entries at the end (all copies).
    pub l2_entries: u64,
    /// Busiest L2 node's share of node requests, percent.
    pub l2_hottest_node_pct: f64,
    /// Database reads in each second of the run.
    pub db_reads_per_s: Vec<u64>,
    /// L2 requests in each second.
    pub l2_requests_per_s: Vec<u64>,
    /// p99 read latency in each second, microseconds.
    pub p99_us_per_s: Vec<u64>,
    /// Stale reads in each second.
    pub stale_per_s: Vec<u64>,
    /// Length of the run, seconds.
    pub seconds: u64,
}

impl SimReport {
    /// Percentage of reads answered by L1.
    pub fn l1_hit_pct(&self) -> f64 {
        round_to(100.0 * self.l1_hits as f64 / self.reads.max(1) as f64, 2)
    }
    /// Percentage of L2 lookups that hit.
    pub fn l2_hit_pct(&self) -> f64 {
        round_to(
            100.0 * self.l2_hits as f64 / self.l2_lookups.max(1) as f64,
            2,
        )
    }
    /// Percentage of reads that reached the database.
    pub fn db_read_pct(&self) -> f64 {
        round_to(100.0 * self.db_reads as f64 / self.reads.max(1) as f64, 2)
    }
    /// Mean database reads per second.
    pub fn db_qps(&self) -> u64 {
        self.db_reads / self.seconds.max(1)
    }
    /// Highest database reads in one second.
    pub fn db_peak_qps(&self) -> u64 {
        self.db_reads_per_s.iter().copied().max().unwrap_or(0)
    }
    /// Mean L2 requests per second.
    pub fn l2_requests_per_sec(&self) -> u64 {
        self.l2_requests / self.seconds.max(1)
    }
    /// Stale reads per million reads.
    pub fn stale_per_million(&self) -> f64 {
        round_to(1e6 * self.stale_reads as f64 / self.reads.max(1) as f64, 1)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Ev {
    Fail(usize),
    Recover(usize),
    WriteCommit(u16, u64),
    Deliver(u16, u64, u64),
    DbRead(u64),
    FetchDone(u64),
}

#[derive(Debug, Clone)]
struct Flight {
    inst: u16,
    key: u64,
    version: u64,
    exists: bool,
    from_db: bool,
    done_us: u64,
    waiters: Vec<u64>,
}

struct State<'a> {
    w: &'a Workload,
    lat: &'a Latency,
    cfg: &'a SimConfig,
    l1s: Vec<NearCache<()>>,
    l2: L2Cluster<()>,
    db: Database<()>,
    bus: Bus,
    db_free: BinaryHeap<Reverse<u64>>,
    rng: SplitMix64,
    flights: IdMap<u64, Flight>,
    next_flight: u64,
    inflight: Vec<IdMap<u64, u64>>,
    events: BinaryHeap<Reverse<(u64, u64, Ev)>>,
    seq: u64,
    hist: Histogram,
    per_s_hist: Vec<Histogram>,
    stale_hist: Histogram,
    r: SimReport,
}

impl State<'_> {
    fn schedule(&mut self, t: u64, ev: Ev) {
        self.seq += 1;
        self.events.push(Reverse((t, self.seq, ev)));
    }

    fn sec(&self, t: u64) -> usize {
        ((t / 1_000_000) as usize).min(self.r.seconds as usize - 1)
    }

    fn rtt(&mut self) -> u64 {
        self.lat.l2_rtt_base_us + self.rng.exp(self.lat.l2_rtt_mean_extra_us) as u64
    }

    /// Reserve a database connection from `at_us` for `service_us`;
    /// returns (start, end).
    fn db_slot(&mut self, at_us: u64, service_us: u64) -> (u64, u64) {
        let Reverse(free) = self.db_free.pop().expect("db servers");
        let start = free.max(at_us);
        let end = start + service_us;
        self.db_free.push(Reverse(end));
        (start, end)
    }

    fn db_service(&mut self) -> u64 {
        self.lat.db_base_us + self.rng.exp(self.lat.db_mean_extra_us) as u64
    }

    fn count_l2(&mut self, t: u64, requests: u32, timeouts: u32) {
        self.r.l2_requests += requests as u64;
        self.r.l2_timeouts += timeouts as u64;
        let s = self.sec(t);
        self.r.l2_requests_per_s[s] += requests as u64;
    }

    /// Record one answered read: latency and staleness.
    fn answer(&mut self, arrival: u64, done: u64, key: u64, version: u64) {
        let lat = done - arrival;
        self.hist.observe(lat);
        let s = self.sec(arrival);
        self.per_s_hist[s].observe(lat);
        let newest = self.db.version_at(key, arrival);
        if version < newest {
            self.r.stale_reads += 1;
            self.r.stale_per_s[s] += 1;
            let since = self.db.committed_at(key, version + 1).unwrap_or(arrival);
            self.stale_hist.observe((arrival - since) / 1000);
        }
    }

    fn read(&mut self, t: u64, inst: u16, key: u64) {
        let i = inst as usize;
        let mut lat = 0;
        if self.cfg.l1.is_some() {
            lat = self.lat.l1_us;
            if let Some((version, _)) = self.l1s[i].get(key, t) {
                self.r.l1_hits += 1;
                self.answer(t, t + lat, key, version);
                return;
            }
            self.r.l1_misses += 1;
        }
        if self.cfg.coalesce {
            if let Some(&id) = self.inflight[i].get(&key) {
                self.flights.get_mut(&id).expect("flight").waiters.push(t);
                self.r.coalesced += 1;
                return;
            }
        }
        self.r.l2_lookups += 1;
        let g = self.l2.get(key, t);
        self.count_l2(t, g.requests, g.timeouts);
        lat += g.timeouts as u64 * self.lat.l2_timeout_us;
        for _ in 0..g.round_trips {
            lat += self.rtt();
        }
        self.next_flight += 1;
        let id = self.next_flight;
        let mut f = Flight {
            inst,
            key,
            version: 0,
            exists: false,
            from_db: false,
            done_us: 0,
            waiters: vec![t],
        };
        match g.found {
            Some((version, value)) => {
                self.r.l2_hits += 1;
                f.version = version;
                f.exists = value.is_some();
                f.done_us = t + lat;
                self.schedule(f.done_us, Ev::FetchDone(id));
            }
            None => {
                f.from_db = true;
                let service = self.db_service();
                let (start, end) = self.db_slot(t + lat, service);
                f.done_us = end;
                self.schedule(start, Ev::DbRead(id));
            }
        }
        self.flights.insert(id, f);
        if self.cfg.coalesce {
            self.inflight[i].insert(key, id);
        }
    }

    fn db_read(&mut self, t: u64, id: u64) {
        let f = self.flights.get_mut(&id).expect("flight");
        let (version, value) = self.db.read(f.key);
        f.version = version;
        f.exists = value.is_some();
        let done = f.done_us;
        self.r.db_reads += 1;
        let s = self.sec(t);
        self.r.db_reads_per_s[s] += 1;
        self.schedule(done, Ev::FetchDone(id));
    }

    fn fetch_done(&mut self, t: u64, id: u64) {
        let f = self.flights.remove(&id).expect("flight");
        if self.cfg.coalesce && self.inflight[f.inst as usize].get(&f.key) == Some(&id) {
            self.inflight[f.inst as usize].remove(&f.key);
        }
        let value = f.exists.then_some(());
        let size = if f.exists { self.w.value_bytes } else { 0 };
        if f.from_db {
            let w = self.l2.set(f.key, f.version, value, size, t);
            self.count_l2(t, w.requests, 0);
            self.r.fills_rejected_older += w.rejected_older as u64;
        }
        if self.cfg.l1.is_some()
            && self.l1s[f.inst as usize].put(f.key, f.version, value, size, t)
                == PutOutcome::RejectedOlder
        {
            self.r.fills_rejected_older += 1;
        }
        for a in f.waiters {
            self.answer(a, t, f.key, f.version);
        }
    }

    fn write(&mut self, t: u64, inst: u16, key: u64) {
        self.r.writes += 1;
        let service = self.db_service();
        let (_, end) = self.db_slot(t, service);
        self.schedule(end, Ev::WriteCommit(inst, key));
    }

    fn write_commit(&mut self, t: u64, inst: u16, key: u64) {
        let version = self.db.write(key, (), t);
        let size = self.w.value_bytes;
        let w = self.l2.set(key, version, Some(()), size, t);
        self.count_l2(t, w.requests, 0);
        // Later readers do not join a fetch from before this write (the same
        // rule as `SingleFlight::forget` in the service).
        self.inflight[inst as usize].remove(&key);
        if self.cfg.l1.is_none() {
            return;
        }
        if self.cfg.local_write_through {
            self.l1s[inst as usize].put(key, version, Some(()), size, t);
        }
        if self.cfg.invalidation {
            self.r.invalidations += 1;
            let msg = Invalidation {
                key,
                version,
                from: inst as usize,
            };
            for (j, at) in self.bus.publish(msg, t) {
                match at {
                    Some(at) => self.schedule(at, Ev::Deliver(j as u16, key, version)),
                    None => self.r.invalidations_lost += 1,
                }
            }
        }
    }

    fn event(&mut self, t: u64, ev: Ev) {
        match ev {
            Ev::Fail(n) => self.l2.fail(n, t),
            Ev::Recover(n) => self.l2.recover(n),
            Ev::WriteCommit(i, k) => self.write_commit(t, i, k),
            Ev::Deliver(i, k, v) => {
                self.inflight[i as usize].remove(&k);
                self.l1s[i as usize].invalidate(k, v, t);
            }
            Ev::DbRead(id) => self.db_read(t, id),
            Ev::FetchDone(id) => self.fetch_done(t, id),
        }
    }
}

/// Run one configuration over `ops` (generated from `w`).
pub fn simulate(w: &Workload, ops: &[Op], cfg: &SimConfig, lat: &Latency) -> SimReport {
    let seconds = w.duration_ms.div_ceil(1000).max(1);
    let l1s = (0..w.instances)
        .map(|i| {
            let mut c = cfg.l1.clone().unwrap_or_default();
            c.seed = c.seed.wrapping_add(i as u64 * 7919);
            NearCache::new(c)
        })
        .collect();
    let mut l2 = L2Cluster::new(cfg.l2.clone());
    for id in (1..=cfg.prewarm_l2.min(w.catalog)).rev() {
        l2.set(id, 1, Some(()), w.value_bytes, 0);
    }
    let prewarm_requests: Vec<u64> = (0..l2.node_count())
        .map(|n| l2.node_stats(n).requests)
        .collect();
    let mut st = State {
        w,
        lat,
        cfg,
        l1s,
        l2,
        db: Database::new(w.catalog, |_| ()),
        bus: Bus::new(lat.bus.clone(), w.instances),
        db_free: (0..lat.db_servers.max(1)).map(|_| Reverse(0)).collect(),
        rng: SplitMix64::new(lat.seed),
        flights: IdMap::default(),
        next_flight: 0,
        inflight: (0..w.instances).map(|_| IdMap::default()).collect(),
        events: BinaryHeap::new(),
        seq: 0,
        hist: Histogram::fine_us(),
        per_s_hist: (0..seconds).map(|_| Histogram::fine_us()).collect(),
        stale_hist: Histogram::fine_us(),
        r: SimReport {
            name: cfg.name.clone(),
            reads: 0,
            writes: 0,
            l1_hits: 0,
            l1_misses: 0,
            coalesced: 0,
            l2_lookups: 0,
            l2_hits: 0,
            db_reads: 0,
            l2_requests: 0,
            l2_timeouts: 0,
            p50_us: 0,
            p95_us: 0,
            p99_us: 0,
            max_us: 0,
            stale_reads: 0,
            stale_max_ms: 0,
            stale_p99_ms: 0,
            invalidations: 0,
            invalidations_lost: 0,
            fills_rejected_older: 0,
            admission_rejected: 0,
            l1_bytes_per_instance: 0,
            l2_entries: 0,
            l2_hottest_node_pct: 0.0,
            db_reads_per_s: vec![0; seconds as usize],
            l2_requests_per_s: vec![0; seconds as usize],
            p99_us_per_s: vec![0; seconds as usize],
            stale_per_s: vec![0; seconds as usize],
            seconds,
        },
    };
    if let Some(f) = cfg.failure {
        st.schedule(f.at_ms * 1000, Ev::Fail(f.node));
        st.schedule(f.recover_ms * 1000, Ev::Recover(f.node));
    }
    let mut next = 0;
    loop {
        let ev_t = st.events.peek().map(|Reverse((t, _, _))| *t);
        let op_t = ops.get(next).map(|o| o.t_us);
        match (ev_t, op_t) {
            (None, None) => break,
            (Some(et), ot) if ot.is_none_or(|ot| et <= ot) => {
                let Reverse((t, _, ev)) = st.events.pop().expect("event");
                st.event(t, ev);
            }
            _ => {
                let o = ops[next];
                next += 1;
                if o.write {
                    st.write(o.t_us, o.instance, o.key);
                } else {
                    st.r.reads += 1;
                    st.read(o.t_us, o.instance, o.key);
                }
            }
        }
    }
    let (p50, p95, p99) = st.hist.percentiles();
    let mut r = st.r;
    r.p50_us = p50;
    r.p95_us = p95;
    r.p99_us = p99;
    r.max_us = st.hist.max();
    r.stale_max_ms = st.stale_hist.max();
    r.stale_p99_ms = st.stale_hist.quantile(0.99).round() as u64;
    r.p99_us_per_s = st.per_s_hist.iter().map(|h| h.percentiles().2).collect();
    if cfg.l1.is_some() {
        let n = st.l1s.len().max(1) as u64;
        r.l1_bytes_per_instance = st.l1s.iter().map(|c| c.memory_bytes() as u64).sum::<u64>() / n;
        r.admission_rejected = st.l1s.iter().map(|c| c.stats().rejected_admission).sum();
    }
    let l2 = &st.l2;
    r.l2_entries = (0..l2.node_count()).map(|n| l2.node_len(n) as u64).sum();
    let run: Vec<u64> = (0..l2.node_count())
        .map(|n| l2.node_stats(n).requests - prewarm_requests[n])
        .collect();
    let total = run.iter().sum::<u64>().max(1);
    r.l2_hottest_node_pct = round_to(
        100.0 * *run.iter().max().unwrap_or(&0) as f64 / total as f64,
        2,
    );
    r
}

/// The standard workload, its requests, and one report per standard
/// configuration.
pub fn run_standard() -> (Workload, Vec<SimReport>) {
    let w = standard_workload();
    let ops = generate(&w);
    let lat = Latency::default();
    let reports = standard_configs()
        .iter()
        .map(|c| simulate(&w, &ops, c, &lat))
        .collect();
    (w, reports)
}

/// The failure workload and one report per failure configuration.
pub fn run_failure() -> (Workload, Vec<SimReport>) {
    let w = failure_workload();
    let ops = generate(&w);
    let lat = Latency::default();
    let reports = failure_configs()
        .iter()
        .map(|c| simulate(&w, &ops, c, &lat))
        .collect();
    (w, reports)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn small() -> Workload {
        Workload {
            instances: 5,
            rate_per_instance: 200.0,
            duration_ms: 4_000,
            catalog: 5_000,
            ..standard_workload()
        }
    }

    fn small_config(l1: Option<Policy>) -> SimConfig {
        let mut c = config("t", l1, 2);
        c.l2.capacity_per_node = 2_000;
        c.prewarm_l2 = 3_000;
        if let Some(l1) = c.l1.as_mut() {
            l1.capacity = 300;
        }
        c
    }

    #[test]
    fn the_workload_is_deterministic_and_has_the_right_mix() {
        let w = small();
        let ops = generate(&w);
        assert_eq!(ops, generate(&w));
        let n = ops.len() as f64;
        assert!((n - 4_000.0).abs() < 200.0, "{n}");
        assert!(ops.windows(2).all(|p| p[0].t_us <= p[1].t_us));
        let writes = ops.iter().filter(|o| o.write).count() as f64 / n;
        assert!(writes < 0.02, "{writes}");
        let missing = ops.iter().filter(|o| o.key > w.catalog).count() as f64 / n;
        assert!((0.003..0.03).contains(&missing), "{missing}");
        assert!(ops.iter().all(|o| (o.instance as usize) < w.instances));
    }

    #[test]
    fn every_read_is_answered_once() {
        let w = small();
        let ops = generate(&w);
        for cfg in [small_config(None), small_config(Some(Policy::WTinyLfu))] {
            let r = simulate(&w, &ops, &cfg, &Latency::default());
            let reads = ops.iter().filter(|o| !o.write).count() as u64;
            assert_eq!(r.reads, reads);
            assert_eq!(r.writes, ops.len() as u64 - reads);
            // Every read is an L1 hit, a coalesced wait or a fetch (L2 lookup).
            assert_eq!(
                r.l1_hits + r.coalesced + r.l2_lookups,
                reads,
                "{}",
                cfg.name
            );
            assert_eq!(r.l2_lookups - r.l2_hits, r.db_reads);
            assert_eq!(r.db_reads_per_s.iter().sum::<u64>(), r.db_reads);
            assert_eq!(r.l2_requests_per_s.iter().sum::<u64>(), r.l2_requests);
            assert_eq!(
                simulate(&w, &ops, &cfg, &Latency::default()),
                r,
                "deterministic"
            );
        }
    }

    #[test]
    fn l1_takes_reads_off_l2() {
        let w = small();
        let ops = generate(&w);
        let a = simulate(&w, &ops, &small_config(None), &Latency::default());
        let b = simulate(
            &w,
            &ops,
            &small_config(Some(Policy::WTinyLfu)),
            &Latency::default(),
        );
        assert_eq!(a.l1_hits, 0);
        assert!(b.l1_hits > b.reads / 4, "{}", b.l1_hit_pct());
        assert!(b.l2_requests < a.l2_requests);
        assert!(b.p50_us < a.p50_us);
        // Without L1 the only stale reads are coalesced waiters that joined
        // a fetch started before a write committed: very few.
        assert!(a.stale_reads * 1_000 < a.reads, "{}", a.stale_reads);
    }
}
