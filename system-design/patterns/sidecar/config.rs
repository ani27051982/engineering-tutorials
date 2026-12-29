//! The sidecar's routing configuration and how it is pushed: an xDS-like
//! versioned snapshot, incremental (delta) updates, ACK and NACK, and the
//! last good config kept.
//!
//! Envoy gets its config from a control plane over xDS: listeners, routes,
//! clusters and endpoints, each a typed resource. A response carries a
//! `version_info` and a nonce; the proxy answers with an ACK (the version it
//! now runs) or a NACK (the version it still runs, and why it refused the
//! new one). In the state-of-the-world variant every response holds every
//! resource; in the incremental (delta) variant only what changed.
//!
//! This lesson keeps the same rules with a small text format:
//!
//! ```text
//! version 3
//! cluster inventory timeout_ms=1000 retries=2 per_try_timeout_ms=200 budget_pct=20 ...
//! endpoint inventory 127.0.0.1:41001
//! endpoint inventory 127.0.0.1:41002
//! route /inventory/ inventory
//! ```
//!
//! and a delta:
//!
//! ```text
//! delta 4 base 3
//! cluster inventory ...        (upsert: the whole cluster with its endpoints)
//! endpoint inventory 127.0.0.1:41003
//! remove old-cluster
//! routes                       (only if the route table changes: replaces it)
//! route /inventory/ inventory
//! ```
//!
//! [`ConfigClient`] is the sidecar's side: it applies a full snapshot or a
//! delta **atomically** (a request sees the old config or the new one,
//! never half of each), refuses an invalid one and keeps running the last
//! good one, refuses a delta whose base is not the version it runs (the
//! control plane must then send a full snapshot), and never goes back to an
//! older version.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::net::SocketAddr;
use std::sync::Arc;

/// Longest timeout, backoff or ejection a config may ask for: one hour. A
/// larger one is a typo, and close to `u64::MAX` it would overflow the times
/// computed from it.
pub const MAX_DURATION_MS: u64 = 3_600_000;
/// Most retries a config may ask for.
pub const MAX_RETRIES: u32 = 100;

/// When and how often to retry, and the budget that caps retries.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RetryPolicy {
    /// Retries after the first try (0 = no retries).
    pub max_retries: u32,
    /// Timeout of one try.
    pub per_try_timeout_ms: u64,
    /// Retries may be at most this percent of requests in the last 10 s
    /// (0 = no budget, retries limited only by `max_retries`).
    pub budget_pct: u32,
    /// ... but at least this many retries per second are always allowed.
    pub min_retries_per_s: u32,
    /// Base of the jittered exponential backoff between tries.
    pub backoff_ms: u64,
}

impl Default for RetryPolicy {
    fn default() -> Self {
        RetryPolicy {
            max_retries: 2,
            per_try_timeout_ms: 250,
            budget_pct: 20,
            min_retries_per_s: 10,
            backoff_ms: 25,
        }
    }
}

/// When to eject an endpoint that keeps failing.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutlierPolicy {
    /// Eject after this many consecutive failures (5xx, timeout, connect
    /// failure); 0 turns outlier detection off.
    pub consecutive_errors: u32,
    /// Ejection time; the n-th ejection of the same endpoint lasts n times
    /// this (capped at 10 times).
    pub base_ejection_ms: u64,
    /// Never eject more than this percent of a cluster's endpoints (but
    /// always allow one).
    pub max_ejection_pct: u32,
}

impl Default for OutlierPolicy {
    fn default() -> Self {
        OutlierPolicy {
            consecutive_errors: 5,
            base_ejection_ms: 30_000,
            max_ejection_pct: 50,
        }
    }
}

/// An upstream service: its endpoints and the policies for calling it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cluster {
    /// Name, referenced by routes.
    pub name: String,
    /// `ip:port` of each endpoint (in a mesh, the endpoints' sidecars). Host
    /// names are refused: this sidecar does not resolve them.
    pub endpoints: Vec<String>,
    /// Deadline for the whole request, retries included.
    pub timeout_ms: u64,
    /// Retries.
    pub retry: RetryPolicy,
    /// Outlier detection.
    pub outlier: OutlierPolicy,
}

impl Cluster {
    /// A cluster with default policies.
    pub fn new(name: &str, endpoints: &[&str]) -> Self {
        Cluster {
            name: name.to_string(),
            endpoints: endpoints.iter().map(|s| s.to_string()).collect(),
            timeout_ms: 1_000,
            retry: RetryPolicy::default(),
            outlier: OutlierPolicy::default(),
        }
    }
}

/// A path prefix sent to a cluster.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct Route {
    /// For example `/inventory/`.
    pub prefix: String,
    /// The cluster name.
    pub cluster: String,
}

/// One complete, versioned configuration.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Snapshot {
    /// Monotonic version (> 0).
    pub version: u64,
    /// Clusters by name (shared, so a delta copies only what it changes).
    pub clusters: BTreeMap<String, Arc<Cluster>>,
    /// The route table; the longest matching prefix wins.
    pub routes: Vec<Route>,
}

impl Snapshot {
    /// An empty snapshot at `version`.
    pub fn new(version: u64) -> Self {
        Snapshot {
            version,
            ..Default::default()
        }
    }

    /// Add a cluster and a route to it.
    pub fn with(mut self, prefix: &str, cluster: Cluster) -> Self {
        self.routes.push(Route {
            prefix: prefix.to_string(),
            cluster: cluster.name.clone(),
        });
        self.clusters
            .insert(cluster.name.clone(), Arc::new(cluster));
        self
    }

    /// The route for `path` (longest prefix).
    pub fn route(&self, path: &str) -> Option<&Route> {
        self.routes
            .iter()
            .filter(|r| path.starts_with(&r.prefix))
            .max_by_key(|r| r.prefix.len())
    }

    /// Number of endpoints over all clusters.
    pub fn endpoint_count(&self) -> usize {
        self.clusters.values().map(|c| c.endpoints.len()).sum()
    }

    /// Semantic checks. A config that fails one is NACKed and the sidecar
    /// keeps the last good one.
    pub fn validate(&self) -> Result<(), String> {
        if self.version == 0 {
            return Err("version must be > 0".into());
        }
        for c in self.clusters.values() {
            if c.timeout_ms == 0 {
                return Err(format!("cluster {}: timeout_ms must be > 0", c.name));
            }
            if c.retry.per_try_timeout_ms == 0 || c.retry.per_try_timeout_ms > c.timeout_ms {
                return Err(format!(
                    "cluster {}: per_try_timeout_ms must be 1..=timeout_ms",
                    c.name
                ));
            }
            if c.retry.budget_pct > 100 || c.outlier.max_ejection_pct > 100 {
                return Err(format!("cluster {}: a percentage above 100", c.name));
            }
            if c.timeout_ms > MAX_DURATION_MS
                || c.retry.backoff_ms > MAX_DURATION_MS
                || c.outlier.base_ejection_ms > MAX_DURATION_MS
            {
                return Err(format!("cluster {}: a time above one hour", c.name));
            }
            if c.retry.max_retries > MAX_RETRIES {
                return Err(format!("cluster {}: retries above {MAX_RETRIES}", c.name));
            }
            let mut seen = BTreeSet::new();
            for e in &c.endpoints {
                if e.parse::<SocketAddr>().map_or(true, |a| a.port() == 0) {
                    return Err(format!("cluster {}: bad endpoint {e:?}", c.name));
                }
                if !seen.insert(e.as_str()) {
                    return Err(format!("cluster {}: duplicate endpoint {e}", c.name));
                }
            }
        }
        let mut prefixes = BTreeSet::new();
        for r in &self.routes {
            if !r.prefix.starts_with('/') {
                return Err(format!("route {:?}: prefix must start with /", r.prefix));
            }
            if !prefixes.insert(r.prefix.as_str()) {
                return Err(format!("route {}: duplicate prefix", r.prefix));
            }
            if !self.clusters.contains_key(&r.cluster) {
                return Err(format!(
                    "route {} -> unknown cluster {}",
                    r.prefix, r.cluster
                ));
            }
        }
        Ok(())
    }

    /// Apply a delta's changes (no version checks: see [`ConfigClient`]).
    pub fn apply(&self, d: &Delta) -> Snapshot {
        let mut next = self.clone();
        next.version = d.version;
        for name in &d.remove {
            next.clusters.remove(name);
        }
        for c in &d.upsert {
            next.clusters.insert(c.name.clone(), c.clone());
        }
        if let Some(r) = &d.routes {
            next.routes = r.clone();
        }
        next
    }

    /// Only the clusters in `deps` and the routes to them (what a sidecar
    /// needs when its service calls only those; Istio's `Sidecar` resource).
    pub fn scoped(&self, deps: &BTreeSet<String>) -> Snapshot {
        Snapshot {
            version: self.version,
            clusters: self
                .clusters
                .iter()
                .filter(|(n, _)| deps.contains(*n))
                .map(|(n, c)| (n.clone(), c.clone()))
                .collect(),
            routes: self
                .routes
                .iter()
                .filter(|r| deps.contains(&r.cluster))
                .cloned()
                .collect(),
        }
    }
}

/// An incremental update from `base` to `version`.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Delta {
    /// The version after applying.
    pub version: u64,
    /// The version it must be applied to.
    pub base: u64,
    /// Clusters added or changed (whole clusters).
    pub upsert: Vec<Arc<Cluster>>,
    /// Clusters removed.
    pub remove: Vec<String>,
    /// A new route table, if it changed.
    pub routes: Option<Vec<Route>>,
}

impl Delta {
    /// True if it changes nothing.
    pub fn is_empty(&self) -> bool {
        self.upsert.is_empty() && self.remove.is_empty() && self.routes.is_none()
    }
}

/// The delta that turns `old` into `new`.
pub fn diff(old: &Snapshot, new: &Snapshot) -> Delta {
    Delta {
        version: new.version,
        base: old.version,
        upsert: new
            .clusters
            .iter()
            .filter(|(n, c)| {
                old.clusters
                    .get(*n)
                    .is_none_or(|o| !Arc::ptr_eq(o, c) && o != *c)
            })
            .map(|(_, c)| c.clone())
            .collect(),
        remove: old
            .clusters
            .keys()
            .filter(|n| !new.clusters.contains_key(*n))
            .cloned()
            .collect(),
        routes: (old.routes != new.routes).then(|| new.routes.clone()),
    }
}

fn encode_cluster(out: &mut String, c: &Cluster) {
    let _ = writeln!(
        out,
        "cluster {} timeout_ms={} retries={} per_try_timeout_ms={} budget_pct={} min_retries_per_s={} backoff_ms={} consecutive_errors={} ejection_ms={} max_ejection_pct={}",
        c.name,
        c.timeout_ms,
        c.retry.max_retries,
        c.retry.per_try_timeout_ms,
        c.retry.budget_pct,
        c.retry.min_retries_per_s,
        c.retry.backoff_ms,
        c.outlier.consecutive_errors,
        c.outlier.base_ejection_ms,
        c.outlier.max_ejection_pct
    );
    for e in &c.endpoints {
        let _ = writeln!(out, "endpoint {} {e}", c.name);
    }
}

/// The text of a full snapshot (its length is what a full push costs).
pub fn encode(s: &Snapshot) -> String {
    let mut out = format!("version {}\n", s.version);
    for c in s.clusters.values() {
        encode_cluster(&mut out, c);
    }
    for r in &s.routes {
        let _ = writeln!(out, "route {} {}", r.prefix, r.cluster);
    }
    out
}

/// The text of a delta (its length is what an incremental push costs).
pub fn encode_delta(d: &Delta) -> String {
    let mut out = format!("delta {} base {}\n", d.version, d.base);
    for c in &d.upsert {
        encode_cluster(&mut out, c);
    }
    for n in &d.remove {
        let _ = writeln!(out, "remove {n}");
    }
    if let Some(routes) = &d.routes {
        out.push_str("routes\n");
        for r in routes {
            let _ = writeln!(out, "route {} {}", r.prefix, r.cluster);
        }
    }
    out
}

/// A parsed push: a full snapshot or a delta.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Update {
    /// State of the world.
    Full(Snapshot),
    /// Incremental.
    Delta(Delta),
}

fn num<T: std::str::FromStr>(v: &str, what: &str, line: usize) -> Result<T, String> {
    v.parse()
        .map_err(|_| format!("line {line}: bad number for {what}: {v:?}"))
}

/// Parse a snapshot or a delta. Syntax errors only; semantics are checked
/// by [`Snapshot::validate`] when it is applied.
pub fn parse(text: &str) -> Result<Update, String> {
    let mut header: Option<(bool, u64, u64)> = None; // (is_delta, version, base)
    let mut clusters: Vec<Cluster> = Vec::new();
    let mut remove = Vec::new();
    let mut routes = Vec::new();
    let mut routes_marker = false;
    for (i, raw) in text.lines().enumerate() {
        let n = i + 1;
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let w: Vec<&str> = line.split_whitespace().collect();
        match (w[0], header.is_some()) {
            ("version", false) if w.len() == 2 => {
                header = Some((false, num(w[1], "version", n)?, 0));
            }
            ("delta", false) if w.len() == 4 && w[2] == "base" => {
                header = Some((true, num(w[1], "version", n)?, num(w[3], "base", n)?));
            }
            ("version" | "delta", _) => return Err(format!("line {n}: misplaced header")),
            (_, false) => {
                return Err(format!(
                    "line {n}: expected `version N` or `delta N base M` first"
                ))
            }
            ("cluster", true) if w.len() >= 2 => {
                if clusters.iter().any(|c| c.name == w[1]) {
                    return Err(format!("line {n}: cluster {} twice", w[1]));
                }
                let mut c = Cluster::new(w[1], &[]);
                for opt in &w[2..] {
                    let (k, v) = opt
                        .split_once('=')
                        .ok_or_else(|| format!("line {n}: option without '=': {opt}"))?;
                    match k {
                        "timeout_ms" => c.timeout_ms = num(v, k, n)?,
                        "retries" => c.retry.max_retries = num(v, k, n)?,
                        "per_try_timeout_ms" => c.retry.per_try_timeout_ms = num(v, k, n)?,
                        "budget_pct" => c.retry.budget_pct = num(v, k, n)?,
                        "min_retries_per_s" => c.retry.min_retries_per_s = num(v, k, n)?,
                        "backoff_ms" => c.retry.backoff_ms = num(v, k, n)?,
                        "consecutive_errors" => c.outlier.consecutive_errors = num(v, k, n)?,
                        "ejection_ms" => c.outlier.base_ejection_ms = num(v, k, n)?,
                        "max_ejection_pct" => c.outlier.max_ejection_pct = num(v, k, n)?,
                        _ => return Err(format!("line {n}: unknown option {k}")),
                    }
                }
                clusters.push(c);
            }
            ("endpoint", true) if w.len() == 3 => {
                let c = clusters
                    .iter_mut()
                    .find(|c| c.name == w[1])
                    .ok_or_else(|| format!("line {n}: endpoint for undeclared cluster {}", w[1]))?;
                c.endpoints.push(w[2].to_string());
            }
            ("route", true) if w.len() == 3 => routes.push(Route {
                prefix: w[1].to_string(),
                cluster: w[2].to_string(),
            }),
            ("remove", true) if w.len() == 2 => remove.push(w[1].to_string()),
            ("routes", true) if w.len() == 1 => routes_marker = true,
            _ => return Err(format!("line {n}: cannot parse {line:?}")),
        }
    }
    let (is_delta, version, base) = header.ok_or("empty config")?;
    if is_delta {
        Ok(Update::Delta(Delta {
            version,
            base,
            upsert: clusters.into_iter().map(Arc::new).collect(),
            remove,
            routes: (routes_marker || !routes.is_empty()).then_some(routes),
        }))
    } else {
        if !remove.is_empty() || routes_marker {
            return Err("`remove` and `routes` are only allowed in a delta".into());
        }
        Ok(Update::Full(Snapshot {
            version,
            clusters: clusters
                .into_iter()
                .map(|c| (c.name.clone(), Arc::new(c)))
                .collect(),
            routes,
        }))
    }
}

/// What became of a push: the sidecar's answer (the xDS ACK or NACK), or
/// that none came.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Applied {
    /// Now running this version.
    Ack(u64),
    /// Refused: still running `kept` (0 = no config yet).
    Nack {
        /// The version still running.
        kept: u64,
        /// The version refused.
        rejected: u64,
        /// Why.
        error: String,
    },
    /// An old version arrived late (a reordered or replayed push): ignored.
    Stale {
        /// The version still running.
        kept: u64,
        /// The version offered.
        offered: u64,
    },
    /// Not an answer: none came (the connection failed or timed out), so
    /// the sidecar may run this version or not. The control plane notes it
    /// and pushes again; it is not a refusal.
    Lost {
        /// The version that was pushed.
        version: u64,
    },
}

impl Applied {
    /// `ack`, `nack`, `stale` or `lost` (a metric label).
    pub fn as_str(&self) -> &'static str {
        match self {
            Applied::Ack(_) => "ack",
            Applied::Nack { .. } => "nack",
            Applied::Stale { .. } => "stale",
            Applied::Lost { .. } => "lost",
        }
    }
}

/// The error text of a NACK caused by a delta on the wrong base. The
/// control plane answers it with a full snapshot.
pub const BASE_MISMATCH: &str = "delta base mismatch";

/// The sidecar's copy of the config.
#[derive(Debug, Default)]
pub struct ConfigClient {
    current: Option<Arc<Snapshot>>,
    /// Pushes accepted.
    pub acks: u64,
    /// Pushes refused.
    pub nacks: u64,
    /// Old pushes ignored.
    pub stale: u64,
    /// The last refusal.
    pub last_error: Option<String>,
}

impl ConfigClient {
    /// No config yet (the sidecar is not ready).
    pub fn new() -> Self {
        ConfigClient::default()
    }

    /// The config in use.
    pub fn current(&self) -> Option<&Arc<Snapshot>> {
        self.current.as_ref()
    }

    /// The version in use (0 if none).
    pub fn version(&self) -> u64 {
        self.current.as_ref().map_or(0, |s| s.version)
    }

    fn nack(&mut self, rejected: u64, error: String) -> Applied {
        self.nacks += 1;
        self.last_error = Some(error.clone());
        Applied::Nack {
            kept: self.version(),
            rejected,
            error,
        }
    }

    /// Apply a full snapshot: validate, check it is newer, swap atomically.
    pub fn apply_full(&mut self, s: Arc<Snapshot>) -> Applied {
        if s.version <= self.version() {
            self.stale += 1;
            return Applied::Stale {
                kept: self.version(),
                offered: s.version,
            };
        }
        if let Err(e) = s.validate() {
            return self.nack(s.version, e);
        }
        self.acks += 1;
        self.current = Some(s);
        Applied::Ack(self.version())
    }

    /// Apply a delta: only on the version it was made from.
    pub fn apply_delta(&mut self, d: &Delta) -> Applied {
        if d.version <= self.version() {
            self.stale += 1;
            return Applied::Stale {
                kept: self.version(),
                offered: d.version,
            };
        }
        let Some(cur) = self.current.clone().filter(|c| c.version == d.base) else {
            let have = self.version();
            return self.nack(
                d.version,
                format!("{BASE_MISMATCH}: have {have}, delta is for {}", d.base),
            );
        };
        let next = cur.apply(d);
        if let Err(e) = next.validate() {
            return self.nack(d.version, e);
        }
        self.acks += 1;
        self.current = Some(Arc::new(next));
        Applied::Ack(self.version())
    }

    /// Parse and apply a pushed document.
    pub fn apply_text(&mut self, text: &str) -> Applied {
        match parse(text) {
            Ok(Update::Full(s)) => self.apply_full(Arc::new(s)),
            Ok(Update::Delta(d)) => self.apply_delta(&d),
            Err(e) => self.nack(0, format!("parse: {e}")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v1() -> Snapshot {
        Snapshot::new(1)
            .with(
                "/inventory/",
                Cluster::new("inventory", &["10.0.0.1:80", "10.0.0.2:80"]),
            )
            .with("/pricing/", Cluster::new("pricing", &["10.0.1.1:80"]))
    }

    #[test]
    fn encode_and_parse_round_trip() {
        let s = v1();
        let text = encode(&s);
        assert!(text.starts_with("version 1\ncluster inventory timeout_ms=1000 retries=2 per_try_timeout_ms=250 budget_pct=20"));
        assert_eq!(parse(&text), Ok(Update::Full(s.clone())));
        let mut next = s.clone();
        next.version = 2;
        next.clusters.remove("pricing");
        next.routes.retain(|r| r.cluster != "pricing");
        let mut inv = (*next.clusters["inventory"]).clone();
        inv.endpoints.push("10.0.0.3:80".into());
        next.clusters.insert("inventory".into(), Arc::new(inv));
        let d = diff(&s, &next);
        assert_eq!(
            (d.version, d.base, d.upsert.len(), d.remove.clone()),
            (2, 1, 1, vec!["pricing".to_string()])
        );
        assert!(d.routes.is_some());
        let dt = encode_delta(&d);
        assert!(dt.starts_with("delta 2 base 1\ncluster inventory"));
        assert!(dt.contains("remove pricing\nroutes\nroute /inventory/ inventory\n"));
        assert_eq!(parse(&dt), Ok(Update::Delta(d.clone())));
        assert_eq!(s.apply(&d), next);
        assert!(diff(&next, &next).is_empty());
    }

    #[test]
    fn parse_errors_name_the_line() {
        for (text, want) in [
            ("", "empty config"),
            ("cluster a", "line 1: expected"),
            ("version x", "line 1: bad number for version"),
            ("version 1\nendpoint a 1.2.3.4:5", "undeclared cluster a"),
            ("version 1\ncluster a speed=9", "unknown option speed"),
            ("version 1\ncluster a\ncluster a", "cluster a twice"),
            ("version 1\nversion 2", "misplaced header"),
            ("version 1\nremove a", "only allowed in a delta"),
            ("version 1\nbogus line", "cannot parse"),
        ] {
            let err = parse(text).unwrap_err();
            assert!(err.contains(want), "{text:?}: {err}");
        }
    }

    #[test]
    fn validation_catches_what_would_break_routing() {
        assert_eq!(v1().validate(), Ok(()));
        let mut s = v1();
        s.routes.push(Route {
            prefix: "/x/".into(),
            cluster: "nope".into(),
        });
        assert!(s.validate().unwrap_err().contains("unknown cluster nope"));
        for (edit, want) in [
            ("timeout_ms=0", "timeout_ms must be > 0"),
            ("per_try_timeout_ms=5000", "per_try_timeout_ms must be"),
            ("budget_pct=150", "above 100"),
            ("timeout_ms=3600001", "a time above one hour"),
            ("backoff_ms=18446744073709551615", "a time above one hour"),
            ("ejection_ms=18446744073709551615", "a time above one hour"),
            ("retries=101", "retries above 100"),
        ] {
            // Later options win, so the edit goes at the end of the line.
            let text = encode(&v1()).replacen(
                "max_ejection_pct=50\nendpoint pricing",
                &format!("max_ejection_pct=50 {edit}\nendpoint pricing"),
                1,
            );
            let Ok(Update::Full(s)) = parse(&text) else {
                panic!()
            };
            assert!(s.validate().unwrap_err().contains(want), "{edit}");
        }
        let dup = Snapshot::new(1).with("/a/", Cluster::new("a", &["10.0.0.1:1", "10.0.0.1:1"]));
        assert!(dup.validate().unwrap_err().contains("duplicate endpoint"));
        let bad = Snapshot::new(1).with("/a/", Cluster::new("a", &["no-port"]));
        assert!(bad.validate().unwrap_err().contains("bad endpoint"));
        // Names are not resolved, so a config with one must not be ACKed.
        for e in ["10.0.0.1:0", "localhost:80", "10.0.0.1:99999", ":80"] {
            let s = Snapshot::new(1).with("/a/", Cluster::new("a", &[e]));
            assert!(s.validate().unwrap_err().contains("bad endpoint"), "{e}");
        }
        let six = Snapshot::new(1).with("/a/", Cluster::new("a", &["[::1]:80"]));
        assert_eq!(six.validate(), Ok(()));
        // A service scaled to zero is a valid config: its calls get 503 UH.
        let none = Snapshot::new(1).with("/a/", Cluster::new("a", &[]));
        assert_eq!(none.validate(), Ok(()));
        let rel = Snapshot::new(1).with("a/", Cluster::new("a", &["10.0.0.1:1"]));
        assert!(rel.validate().unwrap_err().contains("must start with /"));
        assert!(Snapshot::new(0).validate().is_err());
    }

    #[test]
    fn the_client_acks_nacks_keeps_last_good_and_ignores_stale() {
        let mut c = ConfigClient::new();
        assert_eq!(c.version(), 0);
        assert_eq!(c.apply_full(Arc::new(v1())), Applied::Ack(1));
        let mut bad = v1();
        bad.version = 2;
        bad.routes[0].cluster = "typo".into();
        let r = c.apply_full(Arc::new(bad));
        assert!(
            matches!(&r, Applied::Nack { kept: 1, rejected: 2, error } if error.contains("typo"))
        );
        assert_eq!(c.version(), 1, "last good config kept");
        assert_eq!(
            c.apply_full(Arc::new(v1())),
            Applied::Stale {
                kept: 1,
                offered: 1
            }
        );
        // A delta on the wrong base is refused; the right one applies.
        let wrong = Delta {
            version: 3,
            base: 2,
            ..Default::default()
        };
        assert!(
            matches!(c.apply_delta(&wrong), Applied::Nack { kept: 1, error, .. } if error.starts_with(BASE_MISMATCH))
        );
        let mut next = v1();
        next.version = 3;
        let mut inv = (*next.clusters["inventory"]).clone();
        inv.endpoints.pop();
        next.clusters.insert("inventory".into(), Arc::new(inv));
        assert_eq!(c.apply_delta(&diff(&v1(), &next)), Applied::Ack(3));
        assert_eq!(
            c.current().unwrap().clusters["inventory"].endpoints.len(),
            1
        );
        // A delta that would leave a route dangling is refused as a whole.
        let drop_pricing = Delta {
            version: 4,
            base: 3,
            remove: vec!["pricing".into()],
            ..Default::default()
        };
        assert!(matches!(
            c.apply_delta(&drop_pricing),
            Applied::Nack { kept: 3, .. }
        ));
        assert_eq!(c.current().unwrap().clusters.len(), 2);
        assert!(matches!(
            c.apply_text("nonsense"),
            Applied::Nack { rejected: 0, .. }
        ));
        assert_eq!((c.acks, c.nacks, c.stale), (2, 4, 1));
        assert_eq!(Applied::Ack(1).as_str(), "ack");
    }

    #[test]
    fn routing_and_scoping() {
        let s = v1().with("/inventory/admin/", Cluster::new("admin", &["10.9.9.9:80"]));
        assert_eq!(s.route("/inventory/items/1").unwrap().cluster, "inventory");
        assert_eq!(s.route("/inventory/admin/x").unwrap().cluster, "admin");
        assert!(s.route("/other").is_none());
        let deps: BTreeSet<String> = ["inventory".to_string()].into();
        let sc = s.scoped(&deps);
        assert_eq!((sc.clusters.len(), sc.routes.len(), sc.version), (1, 1, 1));
        assert!(sc.validate().is_ok());
        assert_eq!(s.endpoint_count(), 4);
    }
}
