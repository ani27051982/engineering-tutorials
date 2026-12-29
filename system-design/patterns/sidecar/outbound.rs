//! The outbound half of the sidecar: route, pick an endpoint, call it with a
//! timeout, retry within a budget, and eject endpoints that keep failing.
//!
//! Everything here is a deterministic state machine with time passed in, so
//! the real proxy ([`crate::proxy`]), the scripted worked examples and the
//! 1,000-pod simulation ([`crate::sim`]) all run the same code.
//!
//! * **Routing:** longest path prefix to a cluster ([`crate::config`]).
//! * **Load balancing:** round robin over the endpoints that are not
//!   ejected, skipping the ones this request already tried. Each sidecar
//!   starts at its own place in the list (drawn from its seed) and keeps its
//!   place over a config push: if all started at the first endpoint, 1,000
//!   sidecars that begin together would send their first requests to the
//!   same one.
//! * **Timeouts:** a per-try timeout and one deadline for the whole request,
//!   retries included; a try never gets more time than the deadline leaves.
//! * **Retries:** on 5xx, timeout and connect failure for idempotent
//!   methods; only on connect failure (nothing was sent) for the others.
//!   Jittered exponential backoff (full jitter).
//! * **Retry budget:** retries in the last 10 s may be at most
//!   `budget_pct` of requests plus `min_retries_per_s` per second. Without
//!   it, a sick upstream gets every request up to 1 + `max_retries` times:
//!   a retry storm.
//! * **Outlier detection:** `consecutive_errors` failures in a row eject an
//!   endpoint for `base_ejection_ms` x (times ejected); never more than
//!   `max_ejection_pct` of a cluster at once (but always one), so a
//!   cluster-wide problem cannot eject everything. Each sidecar keeps its own view: a sidecar
//!   that sends little traffic detects a bad endpoint slowly.
//!
//! Author: Animesh Kumar Dubey

use crate::config::{Cluster, Snapshot};
use crate::rng::{hash_str, SplitMix64};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

/// How one try ended, from the proxy's point of view.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    /// An answer below 500 (a 404 is the app's answer, not a sick endpoint).
    Ok,
    /// An answer of 500 or more.
    Status5xx,
    /// No complete answer within the try's timeout.
    Timeout,
    /// No connection.
    ConnectFailure,
}

impl Outcome {
    /// The outcome of an HTTP status.
    pub fn of_status(status: u16) -> Outcome {
        if status >= 500 {
            Outcome::Status5xx
        } else {
            Outcome::Ok
        }
    }

    /// Anything but [`Outcome::Ok`].
    pub fn is_failure(self) -> bool {
        self != Outcome::Ok
    }

    /// The metric label.
    pub fn as_str(self) -> &'static str {
        match self {
            Outcome::Ok => "ok",
            Outcome::Status5xx => "5xx",
            Outcome::Timeout => "timeout",
            Outcome::ConnectFailure => "connect_failure",
        }
    }
}

/// Envoy-style response flags for the access log: why a request ended as it
/// did, when the proxy (not the app) decided it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Flag {
    /// The proxy decided nothing: a success, or a failure that was the
    /// upstream's own and is not retried (a 503 to a `POST`, for example).
    None,
    /// No config yet (the sidecar is not ready): `NC`.
    NoConfig,
    /// No route for the path: `NR`.
    NoRoute,
    /// No endpoint to send to: `UH`.
    NoHealthyUpstream,
    /// The upstream did not answer in time: `UT`.
    UpstreamTimeout,
    /// The upstream could not be reached: `UF`.
    ConnectFailure,
    /// Every allowed retry was used: `URX`.
    RetryLimit,
    /// The retry budget refused a retry: `UO` (upstream overflow).
    RetryBudget,
    /// Inbound caller without a valid identity: `UAEX`.
    Unauthenticated,
    /// Inbound caller not allowed by the policy: `RBAC`.
    Forbidden,
    /// The sidecar is draining and takes no new inbound requests: `DRAIN`.
    Draining,
}

impl Flag {
    /// The log value.
    pub fn as_str(self) -> &'static str {
        match self {
            Flag::None => "-",
            Flag::NoConfig => "NC",
            Flag::NoRoute => "NR",
            Flag::NoHealthyUpstream => "UH",
            Flag::UpstreamTimeout => "UT",
            Flag::ConnectFailure => "UF",
            Flag::RetryLimit => "URX",
            Flag::RetryBudget => "UO",
            Flag::Unauthenticated => "UAEX",
            Flag::Forbidden => "RBAC",
            Flag::Draining => "DRAIN",
        }
    }
}

/// Why a failed try was not retried.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RetryStop {
    /// The method or the failure is not safe to retry.
    NotRetriable,
    /// `max_retries` used.
    MaxRetries,
    /// The retry budget is spent.
    Budget,
    /// The backoff would pass the request's deadline.
    Deadline,
}

/// True if a failed try may be retried: any failure for an idempotent
/// method, only a connect failure (nothing reached the app) for the rest.
pub fn retriable(method: &str, outcome: Outcome) -> bool {
    match outcome {
        Outcome::Ok => false,
        Outcome::ConnectFailure => true,
        _ => matches!(method, "GET" | "HEAD" | "OPTIONS" | "PUT" | "DELETE"),
    }
}

/// Retries as a share of requests over the last 10 seconds.
#[derive(Debug, Clone)]
pub struct RetryBudget {
    pct: u32,
    min_per_s: u32,
    buckets: [(u64, u64, u64); 10], // (second, requests, retries)
    /// Retries refused.
    pub refused: u64,
}

impl RetryBudget {
    /// `pct` = 0 means no budget (retries are limited only by count).
    pub fn new(pct: u32, min_per_s: u32) -> Self {
        RetryBudget {
            pct,
            min_per_s,
            buckets: [(u64::MAX, 0, 0); 10],
            refused: 0,
        }
    }

    fn bucket(&mut self, now_ms: u64) -> &mut (u64, u64, u64) {
        let sec = now_ms / 1_000;
        let b = &mut self.buckets[(sec % 10) as usize];
        if b.0 != sec {
            *b = (sec, 0, 0);
        }
        b
    }

    /// Count a new request.
    pub fn on_request(&mut self, now_ms: u64) {
        self.bucket(now_ms).1 += 1;
    }

    /// (requests, retries) in the window ending at `now_ms`.
    pub fn window(&self, now_ms: u64) -> (u64, u64) {
        let sec = now_ms / 1_000;
        self.buckets
            .iter()
            .filter(|b| b.0 != u64::MAX && b.0 + 10 > sec && b.0 <= sec)
            .fold((0, 0), |(r, x), b| (r + b.1, x + b.2))
    }

    /// Take a retry from the budget if there is one left.
    pub fn try_retry(&mut self, now_ms: u64) -> bool {
        if self.pct == 0 {
            self.bucket(now_ms).2 += 1;
            return true;
        }
        let (reqs, retries) = self.window(now_ms);
        let allowed = reqs * self.pct as u64 / 100 + self.min_per_s as u64 * 10;
        if retries < allowed {
            self.bucket(now_ms).2 += 1;
            true
        } else {
            self.refused += 1;
            false
        }
    }
}

#[derive(Debug, Clone, Default)]
struct Health {
    consecutive: u32,
    ejected_until: u64,
    times_ejected: u32,
}

/// Per-cluster state: the round-robin cursor, endpoint health and the
/// retry budget.
#[derive(Debug, Clone)]
pub struct ClusterState {
    cluster: Arc<Cluster>,
    rr: usize,
    health: Vec<Health>,
    /// The retry budget.
    pub budget: RetryBudget,
    /// Ejections so far.
    pub ejections: u64,
}

impl ClusterState {
    /// `start` is the endpoint of the first request.
    fn new(cluster: Arc<Cluster>, start: usize) -> Self {
        let r = &cluster.retry;
        ClusterState {
            health: vec![Health::default(); cluster.endpoints.len()],
            budget: RetryBudget::new(r.budget_pct, r.min_retries_per_s),
            rr: start,
            ejections: 0,
            cluster,
        }
    }

    /// The cluster config.
    pub fn cluster(&self) -> &Arc<Cluster> {
        &self.cluster
    }

    /// Endpoints ejected at `now_ms`.
    pub fn ejected(&self, now_ms: u64) -> usize {
        self.health
            .iter()
            .filter(|h| h.ejected_until > now_ms)
            .count()
    }

    /// True if endpoint `i` is ejected at `now_ms`.
    pub fn is_ejected(&self, i: usize, now_ms: u64) -> bool {
        self.health[i].ejected_until > now_ms
    }

    /// Pick an endpoint: round robin over endpoints that are not ejected and
    /// not in `tried`; if every healthy one was tried, any healthy one; if
    /// all are ejected (a cluster of one, whose endpoint may always be
    /// ejected, or `max_ejection_pct` = 100), any endpoint (panic mode).
    pub fn pick(&mut self, now_ms: u64, tried: &[usize]) -> Option<usize> {
        let n = self.health.len();
        if n == 0 {
            return None;
        }
        let ok = |s: &Self, i: usize, skip_tried: bool, skip_ejected: bool| {
            !(skip_tried && tried.contains(&i)) && !(skip_ejected && s.is_ejected(i, now_ms))
        };
        for (skip_tried, skip_ejected) in
            [(true, true), (false, true), (true, false), (false, false)]
        {
            for k in 0..n {
                let i = (self.rr + k) % n;
                if ok(self, i, skip_tried, skip_ejected) {
                    self.rr = i + 1;
                    return Some(i);
                }
            }
        }
        None
    }

    /// Record a try's outcome on endpoint `i`. True if it was just ejected.
    pub fn record(&mut self, i: usize, outcome: Outcome, now_ms: u64) -> bool {
        let policy = self.cluster.outlier.clone();
        let n = self.health.len();
        let ejected_now = self.ejected(now_ms);
        let h = &mut self.health[i];
        if !outcome.is_failure() {
            h.consecutive = 0;
            return false;
        }
        h.consecutive = h.consecutive.saturating_add(1);
        if policy.consecutive_errors == 0
            || h.consecutive < policy.consecutive_errors
            || h.ejected_until > now_ms
        {
            return false;
        }
        let cap = (n * policy.max_ejection_pct as usize / 100).max(1);
        if ejected_now >= cap {
            return false;
        }
        h.times_ejected += 1;
        h.ejected_until = now_ms + policy.base_ejection_ms * h.times_ejected.min(10) as u64;
        h.consecutive = 0;
        self.ejections += 1;
        true
    }
}

/// The outbound state of one sidecar.
#[derive(Debug)]
pub struct Outbound {
    snapshot: Option<Arc<Snapshot>>,
    clusters: BTreeMap<String, ClusterState>,
    rng: SplitMix64,
    seed: u64,
    first: Option<usize>,
}

impl Outbound {
    /// No config yet. `seed` decides the backoff jitter and the endpoint
    /// each cluster's round robin starts at.
    pub fn new(seed: u64) -> Self {
        Outbound {
            snapshot: None,
            clusters: BTreeMap::new(),
            rng: SplitMix64::new(seed),
            seed,
            first: None,
        }
    }

    /// Start every round robin at endpoint `i` instead of a drawn one: for
    /// worked examples and tests that name endpoints.
    pub fn starting_at(mut self, i: usize) -> Self {
        self.first = Some(i);
        self
    }

    /// Where the round robin of a new cluster starts: another place for
    /// every sidecar (seed) and cluster.
    fn start(&self, c: &Cluster) -> usize {
        if let Some(i) = self.first {
            return i;
        }
        let n = c.endpoints.len().max(1) as u64;
        SplitMix64::new(self.seed ^ hash_str(&c.name)).below(n) as usize
    }

    /// The config version in use (0: none).
    pub fn version(&self) -> u64 {
        self.snapshot.as_ref().map_or(0, |s| s.version)
    }

    /// Switch to a new config atomically. Endpoint health carries over for
    /// endpoints that are still there, the budget and the round-robin
    /// position for clusters that are.
    pub fn set_snapshot(&mut self, s: Arc<Snapshot>) {
        let mut next = BTreeMap::new();
        for (name, c) in &s.clusters {
            let state = match self.clusters.remove(name) {
                Some(old) if Arc::ptr_eq(&old.cluster, c) || *old.cluster == **c => ClusterState {
                    cluster: c.clone(),
                    ..old
                },
                Some(old) => {
                    let mut st = ClusterState::new(c.clone(), old.rr);
                    st.budget = old.budget.clone();
                    st.ejections = old.ejections;
                    for (i, e) in c.endpoints.iter().enumerate() {
                        if let Some(j) = old.cluster.endpoints.iter().position(|x| x == e) {
                            st.health[i] = old.health[j].clone();
                        }
                    }
                    st
                }
                None => ClusterState::new(c.clone(), self.start(c)),
            };
            next.insert(name.clone(), state);
        }
        self.clusters = next;
        self.snapshot = Some(s);
    }

    /// The route for `path`: (matched prefix, cluster).
    pub fn route(&self, path: &str) -> Result<(String, Arc<Cluster>), Flag> {
        let s = self.snapshot.as_ref().ok_or(Flag::NoConfig)?;
        let r = s.route(path).ok_or(Flag::NoRoute)?;
        let c = s.clusters.get(&r.cluster).ok_or(Flag::NoRoute)?;
        Ok((r.prefix.clone(), c.clone()))
    }

    /// The state of one cluster.
    pub fn cluster(&self, name: &str) -> Option<&ClusterState> {
        self.clusters.get(name)
    }

    /// Mutable state of one cluster.
    pub fn cluster_mut(&mut self, name: &str) -> Option<&mut ClusterState> {
        self.clusters.get_mut(name)
    }

    /// Every cluster's state.
    pub fn clusters(&self) -> impl Iterator<Item = (&String, &ClusterState)> {
        self.clusters.iter()
    }

    /// A new request to `cluster` (counted by the retry budget).
    pub fn begin(&mut self, cluster: &str, now_ms: u64) {
        if let Some(c) = self.clusters.get_mut(cluster) {
            c.budget.on_request(now_ms);
        }
    }

    /// Pick an endpoint whose address is not in `tried`: (index, address).
    /// Addresses, because a push may have changed the list since the last
    /// try, and the endpoint that just failed may be at another index now.
    pub fn pick(
        &mut self,
        cluster: &str,
        now_ms: u64,
        tried: &[String],
    ) -> Result<(usize, String), Flag> {
        let c = self.clusters.get_mut(cluster).ok_or(Flag::NoRoute)?;
        let eps = c.cluster.endpoints.iter().enumerate();
        let tried: Vec<usize> = eps
            .filter(|(_, e)| tried.contains(e))
            .map(|(i, _)| i)
            .collect();
        let i = c.pick(now_ms, &tried).ok_or(Flag::NoHealthyUpstream)?;
        Ok((i, c.cluster.endpoints[i].clone()))
    }

    /// Record a try's outcome by address (the config may have changed while
    /// the try was in flight). True if the endpoint was just ejected.
    pub fn record(&mut self, cluster: &str, endpoint: &str, outcome: Outcome, now_ms: u64) -> bool {
        let Some(c) = self.clusters.get_mut(cluster) else {
            return false;
        };
        match c.cluster.endpoints.iter().position(|e| e == endpoint) {
            Some(i) => c.record(i, outcome, now_ms),
            None => false,
        }
    }

    /// After a failed try (`tries` done so far, `elapsed_ms` since the
    /// request began): the backoff before the next try, or why not.
    pub fn after_failure(
        &mut self,
        cluster: &str,
        method: &str,
        tries: u32,
        outcome: Outcome,
        elapsed_ms: u64,
        now_ms: u64,
    ) -> Result<u64, RetryStop> {
        let Some(c) = self.clusters.get_mut(cluster) else {
            return Err(RetryStop::NotRetriable);
        };
        if !retriable(method, outcome) {
            return Err(RetryStop::NotRetriable);
        }
        if tries > c.cluster.retry.max_retries {
            return Err(RetryStop::MaxRetries);
        }
        let base = c.cluster.retry.backoff_ms.max(1);
        let cap = base << (tries - 1).min(6);
        let backoff = self.rng.below(cap + 1);
        if elapsed_ms + backoff >= c.cluster.timeout_ms {
            return Err(RetryStop::Deadline);
        }
        if !c.budget.try_retry(now_ms) {
            return Err(RetryStop::Budget);
        }
        Ok(backoff)
    }
}

/// One try of a request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Try {
    /// The endpoint.
    pub endpoint: String,
    /// How it ended.
    pub outcome: Outcome,
    /// True if this try ejected the endpoint.
    pub ejected: bool,
}

/// A whole outbound request.
#[derive(Debug, Clone)]
pub struct Call<R> {
    /// The last answer received (a 5xx is returned as is if it was the last).
    pub reply: Option<R>,
    /// The response flag.
    pub flag: Flag,
    /// Every try.
    pub tries: Vec<Try>,
    /// Why the last failure was not retried.
    pub stop: Option<RetryStop>,
}

/// How [`drive`] sends one try: (endpoint, timeout in ms) -> outcome and
/// the reply, if any.
pub type SendTry<'a, R> = dyn FnMut(&str, u64) -> (Outcome, Option<R>) + 'a;

/// Run one request through `ob`: pick, send, record, retry. The lock is held
/// only for decisions, never while `send` waits on the network. `send` gets
/// the endpoint and the try's timeout; `sleep` waits out a backoff (a real
/// sleep in the proxy, a clock advance in the worked examples).
pub fn drive<R>(
    ob: &Mutex<Outbound>,
    cluster: &Cluster,
    method: &str,
    clock: &dyn Fn() -> u64,
    sleep: &mut dyn FnMut(u64),
    send: &mut SendTry<'_, R>,
) -> Call<R> {
    let lock = || ob.lock().unwrap_or_else(|p| p.into_inner());
    let start = clock();
    lock().begin(&cluster.name, start);
    let mut tried = Vec::new();
    let mut tries = Vec::new();
    loop {
        let now = clock();
        let picked = lock().pick(&cluster.name, now, &tried);
        let (_, endpoint) = match picked {
            Ok(p) => p,
            Err(flag) => {
                return Call {
                    reply: None,
                    flag,
                    tries,
                    stop: None,
                };
            }
        };
        let remaining = (start + cluster.timeout_ms).saturating_sub(now);
        if remaining == 0 {
            return Call {
                reply: None,
                flag: Flag::UpstreamTimeout,
                tries,
                stop: Some(RetryStop::Deadline),
            };
        }
        let budget = cluster.retry.per_try_timeout_ms.min(remaining);
        let (outcome, reply) = send(&endpoint, budget);
        let now = clock();
        let ejected = lock().record(&cluster.name, &endpoint, outcome, now);
        tries.push(Try {
            endpoint: endpoint.clone(),
            outcome,
            ejected,
        });
        if !outcome.is_failure() {
            return Call {
                reply,
                flag: Flag::None,
                tries,
                stop: None,
            };
        }
        let decision = lock().after_failure(
            &cluster.name,
            method,
            tries.len() as u32,
            outcome,
            // The system clock can be set back while a try is in flight.
            now.saturating_sub(start),
            now,
        );
        match decision {
            Ok(backoff) => {
                sleep(backoff);
                tried.push(endpoint);
            }
            Err(stop) => {
                let flag = match (stop, outcome) {
                    (RetryStop::Budget, _) => Flag::RetryBudget,
                    (RetryStop::MaxRetries, _) if cluster.retry.max_retries > 0 => Flag::RetryLimit,
                    (_, Outcome::Timeout) => Flag::UpstreamTimeout,
                    (_, Outcome::ConnectFailure) => Flag::ConnectFailure,
                    _ => Flag::None,
                };
                return Call {
                    reply,
                    flag,
                    tries,
                    stop: Some(stop),
                };
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Cluster;
    use std::cell::Cell;

    fn cluster(n: usize, consecutive: u32) -> Cluster {
        let eps: Vec<String> = (0..n).map(|i| format!("10.0.0.{i}:80")).collect();
        let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
        let mut c = Cluster::new("inv", &refs);
        c.outlier.consecutive_errors = consecutive;
        c.outlier.base_ejection_ms = 1_000;
        c
    }

    fn outbound(c: Cluster) -> Outbound {
        let mut ob = Outbound::new(1).starting_at(0);
        ob.set_snapshot(Arc::new(Snapshot::new(1).with("/inv/", c)));
        ob
    }

    #[test]
    fn sidecars_start_at_different_endpoints_and_keep_their_place_over_a_push() {
        let snap = |v: u64, last: &str| {
            let mut c = cluster(10, 0);
            c.endpoints[9] = last.into();
            Arc::new(Snapshot::new(v).with("/inv/", c))
        };
        let mut first = [0u32; 10];
        for seed in 0..1_000u64 {
            let mut ob = Outbound::new(crate::rng::mix(seed));
            ob.set_snapshot(snap(1, "10.0.0.9:80"));
            let i = ob.pick("inv", 0, &[]).unwrap().0;
            first[i] += 1;
            // A push that changes the cluster does not send it back.
            ob.set_snapshot(snap(2, "10.0.0.99:80"));
            assert_eq!(ob.pick("inv", 0, &[]).unwrap().0, (i + 1) % 10);
        }
        assert!(first.iter().all(|&n| (60..150).contains(&n)), "{first:?}");
    }

    #[test]
    fn a_retry_avoids_the_endpoint_that_failed_even_if_a_push_moved_it() {
        let ob = Mutex::new(outbound(cluster(2, 0)));
        let c = cluster(2, 0);
        let mut calls = 0;
        let mut send = |_: &str, _: u64| {
            calls += 1;
            if calls == 1 {
                // While the first try runs, a push swaps the two endpoints.
                let mut swapped = cluster(2, 0);
                swapped.endpoints.reverse();
                ob.lock()
                    .unwrap()
                    .set_snapshot(Arc::new(Snapshot::new(2).with("/inv/", swapped)));
            }
            (Outcome::Status5xx, Some(503u16))
        };
        let call = drive(&ob, &c, "GET", &|| 0, &mut |_| {}, &mut send);
        assert_ne!(call.tries[0].endpoint, call.tries[1].endpoint);
    }

    #[test]
    fn a_clock_set_back_during_a_try_does_not_end_the_request() {
        let ob = Mutex::new(outbound(cluster(2, 0)));
        let now = Cell::new(100_000u64);
        let mut calls = 0;
        let mut send = |_: &str, _: u64| {
            calls += 1;
            now.set(50_000); // the system clock is corrected by 50 s
            if calls == 1 {
                (Outcome::Status5xx, Some(503u16))
            } else {
                (Outcome::Ok, Some(200))
            }
        };
        let c = cluster(2, 0);
        let call = drive(&ob, &c, "GET", &|| now.get(), &mut |_| {}, &mut send);
        assert_eq!((call.reply, call.tries.len()), (Some(200), 2));
    }

    #[test]
    fn routes_and_flags_without_config() {
        let ob = Outbound::new(1);
        assert_eq!(ob.route("/inv/1").unwrap_err(), Flag::NoConfig);
        let ob = outbound(cluster(2, 0));
        assert_eq!(ob.route("/nope").unwrap_err(), Flag::NoRoute);
        assert_eq!(ob.route("/inv/1").unwrap().0, "/inv/");
        assert_eq!(Flag::RetryBudget.as_str(), "UO");
    }

    #[test]
    fn round_robin_skips_tried_and_ejected_endpoints() {
        let mut ob = outbound(cluster(3, 2));
        let picks: Vec<usize> = (0..4).map(|_| ob.pick("inv", 0, &[]).unwrap().0).collect();
        assert_eq!(picks, vec![0, 1, 2, 0]);
        let tried = ["10.0.0.1:80".to_string(), "10.0.0.2:80".to_string()];
        assert_eq!(ob.pick("inv", 0, &tried).unwrap().0, 0);
        assert!(!ob.record("inv", "10.0.0.1:80", Outcome::Timeout, 10));
        assert!(
            ob.record("inv", "10.0.0.1:80", Outcome::Status5xx, 20),
            "2nd failure ejects"
        );
        let c = ob.cluster("inv").unwrap();
        assert_eq!((c.ejected(20), c.ejections), (1, 1));
        let picks: Vec<usize> = (0..4)
            .map(|_| ob.pick("inv", 500, &[]).unwrap().0)
            .collect();
        assert!(!picks.contains(&1), "{picks:?}");
        // Back after 1,000 ms; the second ejection lasts 2,000 ms.
        assert!(!ob.cluster("inv").unwrap().is_ejected(1, 1_020));
        ob.record("inv", "10.0.0.1:80", Outcome::Timeout, 1_100);
        assert!(ob.record("inv", "10.0.0.1:80", Outcome::Timeout, 1_200));
        assert!(ob.cluster("inv").unwrap().is_ejected(1, 3_199));
        assert!(!ob.cluster("inv").unwrap().is_ejected(1, 3_200));
    }

    #[test]
    fn a_success_resets_the_count_and_the_cap_limits_ejections() {
        let mut ob = outbound(cluster(4, 2));
        ob.record("inv", "10.0.0.0:80", Outcome::Timeout, 0);
        ob.record("inv", "10.0.0.0:80", Outcome::Ok, 1);
        assert!(
            !ob.record("inv", "10.0.0.0:80", Outcome::Timeout, 2),
            "count was reset"
        );
        // 50% of 4: at most 2 ejected at once.
        let mut ejected = 0;
        for e in 0..4 {
            for t in 0..2 {
                if ob.record(
                    "inv",
                    &format!("10.0.0.{e}:80"),
                    Outcome::ConnectFailure,
                    10 + t,
                ) {
                    ejected += 1;
                }
            }
        }
        assert_eq!((ejected, ob.cluster("inv").unwrap().ejected(20)), (2, 2));
        // One endpoint, all failing: it can be ejected, and then panic mode.
        let mut one = outbound(cluster(1, 1));
        assert!(one.record("inv", "10.0.0.0:80", Outcome::Timeout, 0));
        assert_eq!(one.pick("inv", 1, &[]).unwrap().0, 0, "panic mode");
        let mut empty = outbound(cluster(0, 1));
        assert_eq!(
            empty.pick("inv", 0, &[]).unwrap_err(),
            Flag::NoHealthyUpstream
        );
    }

    #[test]
    fn the_budget_caps_retries_at_a_share_of_requests() {
        let mut b = RetryBudget::new(20, 0);
        for _ in 0..100 {
            b.on_request(0);
        }
        let allowed = (0..50).filter(|_| b.try_retry(500)).count();
        assert_eq!((allowed, b.refused), (20, 30));
        assert_eq!(b.window(500), (100, 20));
        // Ten seconds later the window is empty again.
        assert_eq!(b.window(10_500), (0, 0));
        let mut floor = RetryBudget::new(20, 1);
        assert_eq!(
            (0..20).filter(|_| floor.try_retry(0)).count(),
            10,
            "1/s x 10 s"
        );
        let mut none = RetryBudget::new(0, 0);
        assert!((0..100).all(|_| none.try_retry(0)));
    }

    #[test]
    fn retry_rules_follow_method_count_deadline_and_budget() {
        assert!(retriable("GET", Outcome::Timeout));
        assert!(!retriable("POST", Outcome::Timeout));
        assert!(!retriable("POST", Outcome::Status5xx));
        assert!(retriable("POST", Outcome::ConnectFailure));
        assert!(!retriable("GET", Outcome::Ok));
        let mut c = cluster(3, 0);
        c.retry.max_retries = 2;
        c.retry.min_retries_per_s = 10;
        let mut ob = outbound(c);
        ob.begin("inv", 0);
        assert_eq!(
            ob.after_failure("inv", "POST", 1, Outcome::Status5xx, 10, 10),
            Err(RetryStop::NotRetriable)
        );
        let b = ob
            .after_failure("inv", "GET", 1, Outcome::Status5xx, 10, 10)
            .unwrap();
        assert!(b <= 25);
        assert!(
            ob.after_failure("inv", "GET", 2, Outcome::Status5xx, 10, 10)
                .unwrap()
                <= 50
        );
        assert_eq!(
            ob.after_failure("inv", "GET", 3, Outcome::Status5xx, 10, 10),
            Err(RetryStop::MaxRetries)
        );
        assert_eq!(
            ob.after_failure("inv", "GET", 1, Outcome::Timeout, 1_000, 10),
            Err(RetryStop::Deadline)
        );
    }

    #[test]
    fn drive_retries_on_another_endpoint_and_sets_flags() {
        let mut c = cluster(3, 0);
        c.retry.per_try_timeout_ms = 100;
        let ob = Mutex::new(outbound(c.clone()));
        let now = Cell::new(0u64);
        let clock = || now.get();
        let mut sleep = |ms: u64| now.set(now.get() + ms);
        // Endpoint 0 times out, endpoint 1 answers.
        let mut send = |ep: &str, t: u64| {
            if ep.ends_with(".0:80") {
                now.set(now.get() + t);
                (Outcome::Timeout, None)
            } else {
                now.set(now.get() + 5);
                (Outcome::Ok, Some(200u16))
            }
        };
        let call = drive(&ob, &c, "GET", &clock, &mut sleep, &mut send);
        assert_eq!(
            (call.reply, call.flag, call.tries.len()),
            (Some(200), Flag::None, 2)
        );
        assert_eq!(call.tries[0].endpoint, "10.0.0.0:80");
        assert_ne!(call.tries[1].endpoint, call.tries[0].endpoint);
        // Everything fails with 503: the last 503 is returned, flag URX.
        let mut fail = |_: &str, _: u64| (Outcome::Status5xx, Some(503u16));
        let call = drive(&ob, &c, "GET", &clock, &mut sleep, &mut fail);
        assert_eq!(
            (call.reply, call.flag, call.tries.len()),
            (Some(503), Flag::RetryLimit, 3)
        );
        assert_eq!(call.stop, Some(RetryStop::MaxRetries));
        // A POST that times out is not retried.
        let mut slow = |_: &str, t: u64| {
            now.set(now.get() + t);
            (Outcome::Timeout, None::<u16>)
        };
        let call = drive(&ob, &c, "POST", &clock, &mut sleep, &mut slow);
        assert_eq!(
            (call.flag, call.tries.len(), call.stop),
            (Flag::UpstreamTimeout, 1, Some(RetryStop::NotRetriable))
        );
    }

    #[test]
    fn health_survives_a_config_change_for_endpoints_that_stay() {
        let mut ob = outbound(cluster(3, 1));
        assert!(ob.record("inv", "10.0.0.2:80", Outcome::Timeout, 0));
        let mut c = cluster(3, 1);
        c.endpoints[0] = "10.0.0.9:80".into();
        ob.set_snapshot(Arc::new(Snapshot::new(2).with("/inv/", c)));
        let st = ob.cluster("inv").unwrap();
        assert!(st.is_ejected(2, 10), "10.0.0.2 still ejected");
        assert!(!st.is_ejected(0, 10));
        assert_eq!((ob.version(), st.ejections), (2, 1));
    }
}
