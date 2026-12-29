//! The control plane's side of config distribution: who needs which push,
//! full or incremental, scoped or not, and how sidecars are spread over
//! control-plane replicas.
//!
//! A control plane (istiod, the Linkerd destination service, Consul) watches
//! the cluster and turns it into proxy config. Every change has to reach
//! every sidecar it affects, and with 1,000 pods that fan-out is the
//! control plane's main cost:
//!
//! * **Full (state of the world) push:** every affected sidecar gets its
//!   whole config again. Bytes per change = sidecars x config size.
//! * **Incremental (delta) push:** only the changed resources. Bytes per
//!   change = sidecars x change size. A sidecar that missed a version (or
//!   refused a delta) gets a full push instead.
//! * **Scoping:** a sidecar gets only the clusters its service calls
//!   (Istio's `Sidecar` resource, Linkerd's per-destination subscriptions).
//!   It shrinks every config, and a change to a cluster reaches only the
//!   sidecars that call it.
//! * **Subsetting:** for a very large service (a hot key: hundreds of
//!   endpoints that every pod calls), each client gets a deterministic
//!   subset of the endpoints, so replacing one endpoint reaches k/n of the
//!   clients ([`deterministic_subset`]).
//! * **Restart:** versions live in memory and start at 1 again, but the
//!   sidecars kept their config and refuse older versions. The first `stale`
//!   answer tells the control plane how far the mesh was; it continues from
//!   there ([`ControlPlane::on_reply`]).
//! * **Sharding the control plane:** sidecars are spread over replicas by
//!   rendezvous hashing ([`rendezvous`]): adding a replica moves about 1/n
//!   of the sidecars (each move is a reconnect and a full push), where
//!   `hash mod n` would move most of them.
//!
//! Author: Animesh Kumar Dubey

use crate::config::{diff, encode, encode_delta, Applied, Delta, Snapshot, BASE_MISMATCH};
use crate::rng::{hash_str, SplitMix64};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::Arc;

/// How changes are sent.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PushMode {
    /// State of the world: the whole (scoped) config every time.
    Full,
    /// Delta xDS: only what changed since the version the sidecar ACKed.
    Incremental,
}

/// What is sent.
#[derive(Debug, Clone)]
pub enum Payload {
    /// A whole snapshot.
    Full(Arc<Snapshot>),
    /// A delta.
    Delta(Arc<Delta>),
}

/// One push to one sidecar.
#[derive(Debug, Clone)]
pub struct Push {
    /// The version it brings the sidecar to.
    pub version: u64,
    /// The config.
    pub payload: Payload,
    /// Encoded size on the wire.
    pub bytes: usize,
}

impl Push {
    /// The encoded text (what the mesh demo POSTs to `/admin/config`).
    pub fn text(&self) -> String {
        match &self.payload {
            Payload::Full(s) => encode(s),
            Payload::Delta(d) => encode_delta(d),
        }
    }

    /// True for a full push.
    pub fn is_full(&self) -> bool {
        matches!(self.payload, Payload::Full(_))
    }
}

#[derive(Debug, Clone)]
struct Sub {
    /// The newest version this sidecar is known to match: the one it ACKed,
    /// or a later one that changed nothing in its scope.
    acked: u64,
    scope: Option<usize>,
    /// The config it really runs, the base of its next delta. Not the same
    /// as `acked`: a skipped version was never sent. `None`: not known, so
    /// the next push is a full one.
    running: Option<Arc<Snapshot>>,
    /// The last push, until it is answered.
    sent: Option<Arc<Snapshot>>,
    /// A push whose answer was lost: the sidecar may run it or not.
    lost: Option<u64>,
    /// The newest version this sidecar refused as invalid: not resent.
    refused: u64,
}

/// Totals since the control plane started.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PushStats {
    /// Full pushes sent.
    pub full: u64,
    /// Delta pushes sent.
    pub delta: u64,
    /// Bytes sent.
    pub bytes: u64,
    /// Sidecars brought to a new version without a push (the change was
    /// outside their scope).
    pub skipped: u64,
    /// NACKs received.
    pub nacks: u64,
}

/// Scope, base version (0: a full push).
type PushKey = (Option<usize>, u64);

/// Versions, subscribers and what each one has acknowledged. Only the newest
/// snapshot is kept, plus the ones some sidecar still runs, so memory does
/// not grow with the number of versions.
#[derive(Debug)]
pub struct ControlPlane {
    /// Full or incremental.
    pub mode: PushMode,
    newest: Option<Arc<Snapshot>>,
    latest: u64,
    scopes: Vec<Arc<BTreeSet<String>>>,
    scope_ids: HashMap<Vec<String>, usize>,
    subs: BTreeMap<String, Sub>,
    /// Views of the newest snapshot, by scope.
    scoped_cache: HashMap<usize, Arc<Snapshot>>,
    /// Encoded pushes of the newest snapshot.
    push_cache: HashMap<PushKey, (Payload, usize)>,
    /// Totals.
    pub stats: PushStats,
}

impl ControlPlane {
    /// An empty control plane.
    pub fn new(mode: PushMode) -> Self {
        ControlPlane {
            mode,
            newest: None,
            latest: 0,
            scopes: Vec::new(),
            scope_ids: HashMap::new(),
            subs: BTreeMap::new(),
            scoped_cache: HashMap::new(),
            push_cache: HashMap::new(),
            stats: PushStats::default(),
        }
    }

    /// A sidecar connects. `scope` is the clusters its service calls
    /// (`None`: the whole mesh). It has no config yet.
    pub fn subscribe(&mut self, pod: &str, scope: Option<&[String]>) {
        let scope = scope.map(|deps| {
            let mut key: Vec<String> = deps.to_vec();
            key.sort();
            key.dedup();
            match self.scope_ids.get(&key) {
                Some(&id) => id,
                None => {
                    let id = self.scopes.len();
                    self.scopes.push(Arc::new(key.iter().cloned().collect()));
                    self.scope_ids.insert(key, id);
                    id
                }
            }
        });
        self.subs.insert(
            pod.to_string(),
            Sub {
                acked: 0,
                scope,
                running: None,
                sent: None,
                lost: None,
                refused: 0,
            },
        );
    }

    /// Publish a new snapshot; it gets the next version, which is returned.
    pub fn publish(&mut self, s: Snapshot) -> u64 {
        self.publish_as(self.latest + 1, s)
    }

    fn publish_as(&mut self, version: u64, mut s: Snapshot) -> u64 {
        self.latest = version;
        s.version = version;
        self.newest = Some(Arc::new(s));
        self.scoped_cache.clear();
        self.push_cache.clear();
        version
    }

    /// The newest version.
    pub fn latest(&self) -> u64 {
        self.latest
    }

    /// The newest snapshot.
    pub fn snapshot(&self) -> Option<&Arc<Snapshot>> {
        self.newest.as_ref()
    }

    /// The newest version `pod` is known to match: acknowledged, or later
    /// with no change in its scope (0: none).
    pub fn acked(&self, pod: &str) -> u64 {
        self.subs.get(pod).map_or(0, |s| s.acked)
    }

    /// Subscribers that need nothing: they run the newest version, or one
    /// that is the same as far as their scope goes.
    pub fn converged(&self) -> usize {
        self.subs
            .values()
            .filter(|s| s.acked == self.latest)
            .count()
    }

    /// Subscribers.
    pub fn subscribers(&self) -> usize {
        self.subs.len()
    }

    /// The newest snapshot as `scope` sees it.
    fn view(&mut self, scope: Option<usize>) -> Option<Arc<Snapshot>> {
        let full = self.newest.clone()?;
        Some(match scope {
            None => full,
            Some(id) => self
                .scoped_cache
                .entry(id)
                .or_insert_with(|| Arc::new(full.scoped(&self.scopes[id])))
                .clone(),
        })
    }

    /// What to send `pod` now: `None` if it is up to date, or if nothing
    /// changed inside its scope since the version it runs (then it is
    /// counted as converged without a push).
    pub fn push_for(&mut self, pod: &str) -> Option<Push> {
        let sub = self.subs.get(pod)?;
        let latest = self.latest;
        if sub.acked >= latest || sub.refused >= latest {
            return None;
        }
        let (scope, base) = (sub.scope, sub.running.clone());
        let new = self.view(scope)?;
        if let Some(old) = base.as_ref().filter(|_| scope.is_some()) {
            if old.clusters == new.clusters && old.routes == new.routes {
                self.subs.get_mut(pod)?.acked = latest;
                self.stats.skipped += 1;
                return None;
            }
        }
        let base = base.filter(|_| self.mode == PushMode::Incremental);
        let key = (scope, base.as_ref().map_or(0, |b| b.version));
        let (payload, bytes) = self
            .push_cache
            .entry(key)
            .or_insert_with(|| match &base {
                None => (Payload::Full(new.clone()), encode(&new).len()),
                Some(old) => {
                    let d = diff(old, &new);
                    let b = encode_delta(&d).len();
                    (Payload::Delta(Arc::new(d)), b)
                }
            })
            .clone();
        if base.is_none() {
            self.stats.full += 1;
        } else {
            self.stats.delta += 1;
        }
        self.stats.bytes += bytes as u64;
        self.subs.get_mut(pod)?.sent = Some(new);
        Some(Push {
            version: latest,
            payload,
            bytes,
        })
    }

    /// Record what a sidecar answered to a push, or that no answer came.
    pub fn on_reply(&mut self, pod: &str, reply: &Applied) {
        let latest = self.latest;
        let Some(sub) = self.subs.get_mut(pod) else {
            return;
        };
        let sent = sub.sent.take();
        let sent_version = sent.as_ref().map_or(0, |s| s.version);
        let lost = sub.lost.take();
        match reply {
            Applied::Ack(v) => {
                sub.acked = *v;
                sub.running = sent.filter(|s| s.version == *v);
            }
            Applied::Nack {
                kept,
                rejected,
                error,
            } => {
                self.stats.nacks += 1;
                sub.acked = *kept;
                let wrong_base = error.starts_with(BASE_MISMATCH);
                // A delta on the wrong base: resync with a full snapshot.
                if wrong_base || sub.running.as_ref().is_some_and(|r| r.version != *kept) {
                    sub.running = None;
                }
                // Any other NACK is a bad config: sending it again would be
                // refused again, so nothing is resent until a new version.
                // It is the refused version that is bad: a fix published
                // while this answer was on its way must still go out. (A
                // document that cannot be parsed has no version: 0.)
                if !wrong_base {
                    let bad = if *rejected > 0 {
                        *rejected
                    } else {
                        sent_version
                    };
                    sub.refused = sub.refused.max(bad);
                }
            }
            // The answer to a push of which another answer said the same.
            Applied::Stale { kept, .. } if *kept == sub.acked && *kept == latest => {}
            // The push whose answer was lost had arrived after all.
            Applied::Stale { kept, .. } if *kept == latest && lost == Some(latest) => {
                sub.acked = latest;
                sub.running = None;
            }
            // The sidecar runs a version this control plane has not reached,
            // or has just now given out for the first time: they come from
            // before a restart. Continue above it, or the mesh would ignore
            // every change until the count has caught up.
            Applied::Stale { kept, .. } => {
                sub.acked = 0;
                sub.running = None;
                if *kept >= latest {
                    if let Some(s) = self.newest.clone() {
                        self.publish_as(*kept + 1, (*s).clone());
                    }
                }
            }
            // Nothing is known: leave everything as it is and push again.
            Applied::Lost { version } => sub.lost = Some(*version),
        }
    }
}

/// The replica (index into `replicas`) that serves `key`: the one with the
/// highest hash of (key, replica), so adding a replica moves only the keys
/// it wins.
pub fn rendezvous(key: &str, replicas: &[String]) -> usize {
    (0..replicas.len())
        .max_by_key(|&i| hash_str(&format!("{key}|{}", replicas[i])))
        .expect("at least one replica")
}

/// How many keys change replica between two replica sets, with rendezvous
/// hashing and with `hash mod n`.
pub fn reassignments(keys: &[String], before: &[String], after: &[String]) -> (usize, usize) {
    let rv = keys
        .iter()
        .filter(|k| before[rendezvous(k, before)] != after[rendezvous(k, after)])
        .count();
    let md = keys
        .iter()
        .filter(|k| {
            let h = hash_str(k);
            before[(h % before.len() as u64) as usize] != after[(h % after.len() as u64) as usize]
        })
        .count();
    (rv, md)
}

/// Deterministic subsetting (Google SRE book, "Load Balancing in the
/// Datacenter"): client `client` gets `k` of the `backends`. Clients are
/// grouped in rounds of `n / k`; each round shuffles the backends with its
/// own seed and hands out disjoint slices, so every backend gets the same
/// number of clients. A client's subset stays the same while the list keeps
/// its length (a backend replaced in place changes one entry for its own
/// clients); adding or removing a backend shuffles nearly every subset.
pub fn deterministic_subset(backends: &[String], client: u64, k: usize) -> Vec<String> {
    let k = k.clamp(1, backends.len().max(1));
    let subsets = (backends.len() / k).max(1) as u64;
    let round = client / subsets;
    let mut order: Vec<String> = backends.to_vec();
    let mut rng = SplitMix64::new(round.wrapping_mul(0x9E37_79B9) ^ 0x5eed);
    for i in (1..order.len()).rev() {
        let j = rng.below(i as u64 + 1) as usize;
        order.swap(i, j);
    }
    let id = (client % subsets) as usize;
    order[id * k..(id * k + k).min(order.len())].to_vec()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{Cluster, ConfigClient};

    fn mesh(endpoints_of_a: usize) -> Snapshot {
        let eps: Vec<String> = (0..endpoints_of_a)
            .map(|i| format!("10.0.0.{i}:80"))
            .collect();
        let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
        let mut s = Snapshot::new(0)
            .with("/a/", Cluster::new("a", &refs))
            .with("/b/", Cluster::new("b", &["10.0.1.1:80", "10.0.1.2:80"]));
        // Eight more clusters that never change, so a full push is mostly
        // things the sidecar already has.
        for k in 0..8 {
            let eps: Vec<String> = (0..10).map(|i| format!("10.0.{}.{i}:80", k + 2)).collect();
            let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
            s = s.with(&format!("/c{k}/"), Cluster::new(&format!("c{k}"), &refs));
        }
        s
    }

    fn drive(cp: &mut ControlPlane, pods: &[&str], clients: &mut [ConfigClient]) -> (u64, u64) {
        let (mut full, mut delta) = (0, 0);
        for (p, c) in pods.iter().zip(clients.iter_mut()) {
            while let Some(push) = cp.push_for(p) {
                let r = match &push.payload {
                    Payload::Full(s) => {
                        full += 1;
                        c.apply_full(s.clone())
                    }
                    Payload::Delta(d) => {
                        delta += 1;
                        c.apply_delta(d)
                    }
                };
                cp.on_reply(p, &r);
            }
        }
        (full, delta)
    }

    #[test]
    fn incremental_sends_only_the_change_and_full_sends_everything() {
        for mode in [PushMode::Full, PushMode::Incremental] {
            let mut cp = ControlPlane::new(mode);
            let pods = ["p1", "p2", "p3"];
            let mut clients: Vec<ConfigClient> = pods.iter().map(|_| ConfigClient::new()).collect();
            for p in pods {
                cp.subscribe(p, None);
            }
            cp.publish(mesh(10));
            assert_eq!(
                drive(&mut cp, &pods, &mut clients),
                (3, 0),
                "first push is full"
            );
            let first_bytes = cp.stats.bytes;
            cp.publish(mesh(11));
            let (full, delta) = drive(&mut cp, &pods, &mut clients);
            let second = cp.stats.bytes - first_bytes;
            assert_eq!(cp.converged(), 3);
            assert!(clients
                .iter()
                .all(|c| c.current().unwrap().clusters["a"].endpoints.len() == 11));
            match mode {
                PushMode::Full => {
                    assert_eq!((full, delta), (3, 0));
                    assert!(second > first_bytes, "the full config again, now bigger");
                }
                PushMode::Incremental => {
                    assert_eq!((full, delta), (0, 3));
                    assert!(
                        second * 3 < first_bytes,
                        "only cluster a: {second} vs {first_bytes}"
                    );
                }
            }
        }
    }

    #[test]
    fn scoped_sidecars_skip_changes_they_do_not_use() {
        let mut cp = ControlPlane::new(PushMode::Incremental);
        cp.subscribe("calls-a", Some(&["a".to_string()]));
        cp.subscribe("calls-b", Some(&["b".to_string()]));
        let pods = ["calls-a", "calls-b"];
        let mut clients = vec![ConfigClient::new(), ConfigClient::new()];
        cp.publish(mesh(10));
        drive(&mut cp, &pods, &mut clients);
        assert_eq!(clients[1].current().unwrap().clusters.len(), 1, "only b");
        cp.publish(mesh(12));
        assert_eq!(drive(&mut cp, &pods, &mut clients), (0, 1));
        assert_eq!((cp.stats.skipped, cp.converged()), (1, 2));
        assert_eq!(clients[1].version(), 1, "calls-b was never sent version 2");
    }

    #[test]
    fn a_missed_base_gets_a_full_resync_and_a_bad_config_is_not_resent() {
        let mut cp = ControlPlane::new(PushMode::Incremental);
        cp.subscribe("p", None);
        let mut c = ConfigClient::new();
        cp.publish(mesh(3));
        drive(&mut cp, &["p"], std::slice::from_mut(&mut c));
        cp.publish(mesh(4));
        let push = cp.push_for("p").unwrap();
        assert!(!push.is_full());
        // The sidecar restarted and lost its config: the delta is refused.
        let mut fresh = ConfigClient::new();
        let Payload::Delta(d) = &push.payload else {
            panic!()
        };
        let r = fresh.apply_delta(d);
        cp.on_reply("p", &r);
        let again = cp.push_for("p").unwrap();
        assert!(again.is_full() && again.text().starts_with("version 2\n"));
        cp.on_reply(
            "p",
            &fresh.apply_full(match again.payload {
                Payload::Full(s) => s,
                _ => unreachable!(),
            }),
        );
        assert_eq!(cp.acked("p"), 2);
        // A config the sidecar refuses as invalid is not pushed again.
        let mut bad = mesh(4);
        bad.routes[0].cluster = "missing".into();
        cp.publish(bad);
        let p = cp.push_for("p").unwrap();
        let Payload::Delta(d) = &p.payload else {
            panic!()
        };
        cp.on_reply("p", &fresh.apply_delta(d));
        assert!(cp.push_for("p").is_none());
        assert_eq!((fresh.version(), cp.acked("p"), cp.converged()), (2, 2, 0));
        assert_eq!(cp.stats.nacks, 2);
        // The fixed config (version 4) is a delta from the last good one.
        cp.publish(mesh(5));
        let p = cp.push_for("p").unwrap();
        let Payload::Delta(d) = &p.payload else {
            panic!()
        };
        assert_eq!((d.base, d.version), (2, 4));
        cp.on_reply("p", &fresh.apply_delta(d));
        assert_eq!(cp.converged(), 1);
    }

    /// One delivery of whatever `cp` has for `p`, over the text format.
    fn deliver(cp: &mut ControlPlane, p: &str, c: &mut ConfigClient) -> Option<Applied> {
        let push = cp.push_for(p)?;
        let r = c.apply_text(&push.text());
        cp.on_reply(p, &r);
        Some(r)
    }

    #[test]
    fn an_in_scope_change_after_a_skipped_one_is_one_delta() {
        let mut cp = ControlPlane::new(PushMode::Incremental);
        cp.subscribe("calls-a", Some(&["a".to_string()]));
        let mut c = ConfigClient::new();
        cp.publish(mesh(3));
        deliver(&mut cp, "calls-a", &mut c);
        for round in 0..3 {
            let mut other = cp.snapshot().unwrap().as_ref().clone();
            let b = Cluster::new("b", &[&format!("10.0.1.{round}:80")]);
            other.clusters.insert("b".into(), Arc::new(b));
            cp.publish(other);
            assert!(cp.push_for("calls-a").is_none(), "b is not in its scope");
            assert_eq!(cp.converged(), 1);
            cp.publish(mesh(4 + round));
            let r = deliver(&mut cp, "calls-a", &mut c);
            assert_eq!(r, Some(Applied::Ack(cp.latest())));
        }
        assert_eq!((cp.stats.full, cp.stats.delta, cp.stats.nacks), (1, 3, 0));
    }

    #[test]
    fn a_lost_answer_is_pushed_again_whether_or_not_the_push_arrived() {
        for arrived in [false, true] {
            let mut cp = ControlPlane::new(PushMode::Incremental);
            cp.subscribe("p", None);
            let mut c = ConfigClient::new();
            cp.publish(mesh(3));
            deliver(&mut cp, "p", &mut c);
            cp.publish(mesh(4));
            let push = cp.push_for("p").unwrap();
            if arrived {
                c.apply_text(&push.text());
            }
            cp.on_reply("p", &Applied::Lost { version: 2 });
            assert_eq!(cp.acked("p"), 1);
            deliver(&mut cp, "p", &mut c).expect("pushed again");
            assert_eq!((c.version(), cp.converged(), cp.latest()), (2, 1, 2));
            cp.publish(mesh(5));
            deliver(&mut cp, "p", &mut c);
            assert_eq!((c.version(), cp.converged()), (3, 1));
        }
    }

    #[test]
    fn a_late_nack_does_not_hold_back_the_fixed_version() {
        for text in [None, Some("no config at all")] {
            let mut cp = ControlPlane::new(PushMode::Incremental);
            cp.subscribe("p", None);
            let mut c = ConfigClient::new();
            cp.publish(mesh(3));
            deliver(&mut cp, "p", &mut c);
            let mut bad = mesh(4);
            bad.routes[0].cluster = "missing".into();
            cp.publish(bad);
            let push = cp.push_for("p").unwrap();
            cp.publish(mesh(5)); // the fix, while the bad push is in flight
            let r = c.apply_text(text.unwrap_or(&push.text()));
            assert!(matches!(r, Applied::Nack { kept: 1, .. }), "{r:?}");
            cp.on_reply("p", &r);
            assert_eq!(deliver(&mut cp, "p", &mut c), Some(Applied::Ack(3)));
        }
    }

    #[test]
    fn a_restarted_control_plane_continues_above_the_versions_the_mesh_runs() {
        for changes_before in [0, 1, 7, 8, 9] {
            let mut clients = vec![ConfigClient::new(), ConfigClient::new()];
            let pods = ["p", "q"];
            let fresh = || {
                let mut cp = ControlPlane::new(PushMode::Incremental);
                cp.subscribe("p", None);
                cp.subscribe("q", Some(&["a".to_string()]));
                cp
            };
            let mut cp = fresh();
            for i in 0..8 {
                cp.publish(mesh(2 + i));
                drive(&mut cp, &pods, &mut clients);
            }
            assert_eq!(clients[0].version(), 8);
            // The new one starts at version 1 and knows no sidecar's state.
            let mut cp = fresh();
            cp.publish(mesh(20));
            for i in 0..changes_before {
                cp.publish(mesh(21 + i));
            }
            // Twice: a sidecar can answer with a version the other one was
            // already brought to.
            drive(&mut cp, &pods, &mut clients);
            drive(&mut cp, &pods, &mut clients);
            assert_eq!(cp.converged(), 2, "{changes_before}");
            for c in &clients {
                assert_eq!(
                    c.current().unwrap().clusters["a"].endpoints.len(),
                    20 + changes_before
                );
            }
            cp.publish(mesh(5));
            let before = cp.stats.delta;
            drive(&mut cp, &pods, &mut clients);
            assert_eq!((cp.converged(), cp.stats.delta - before), (2, 2));
        }
    }

    #[test]
    fn memory_does_not_grow_with_the_number_of_versions() {
        let mut cp = ControlPlane::new(PushMode::Incremental);
        let pods = ["p", "q"];
        cp.subscribe("p", None);
        cp.subscribe("q", Some(&["b".to_string()]));
        let mut clients = vec![ConfigClient::new(), ConfigClient::new()];
        let first = Arc::new(mesh(1));
        let weak = Arc::downgrade(&first.clusters["a"]);
        cp.publish((*first).clone());
        drop(first);
        for i in 0..50 {
            drive(&mut cp, &pods, &mut clients);
            cp.publish(mesh(2 + i % 3));
        }
        assert!(weak.upgrade().is_none(), "version 1 is still held");
        assert!(cp.scoped_cache.len() <= 1 && cp.push_cache.len() <= 2);
    }

    /// Random changes (some invalid), lost requests and answers, restarts of
    /// a sidecar and of the control plane: once the trouble stops, one round
    /// of pushes brings every sidecar to the newest config of its scope.
    #[test]
    fn whatever_is_lost_or_restarted_every_sidecar_converges() {
        for seed in 0..400u64 {
            let mut rng = SplitMix64::new(seed);
            let pods = ["whole", "a-only", "b-only"];
            let scopes = [None, Some(vec!["a".to_string()]), Some(vec!["b".into()])];
            let start = || {
                let mut cp = ControlPlane::new(PushMode::Incremental);
                for (p, s) in pods.iter().zip(&scopes) {
                    cp.subscribe(p, s.as_deref());
                }
                cp
            };
            let mut cp = start();
            let mut clients: Vec<ConfigClient> = pods.iter().map(|_| ConfigClient::new()).collect();
            let mut want = mesh(3);
            cp.publish(want.clone());
            for _ in 0..40 {
                let i = rng.below(3) as usize;
                match rng.below(10) {
                    0..=2 => {
                        want = mesh(1 + rng.below(6) as usize);
                        cp.publish(want.clone());
                    }
                    3 => {
                        let mut bad = want.clone();
                        bad.routes[rng.below(2) as usize].cluster = "missing".into();
                        cp.publish(bad);
                    }
                    4 => clients[i] = ConfigClient::new(),
                    5 => {
                        cp = start();
                        cp.publish(want.clone());
                    }
                    k => {
                        if let Some(push) = cp.push_for(pods[i]) {
                            let mut r = Applied::Lost {
                                version: push.version,
                            };
                            if k != 6 {
                                r = clients[i].apply_text(&push.text());
                            }
                            if k == 7 {
                                r = Applied::Lost {
                                    version: push.version,
                                };
                            }
                            cp.on_reply(pods[i], &r);
                        }
                    }
                }
            }
            want = mesh(9);
            want.clusters
                .insert("b".into(), Arc::new(Cluster::new("b", &["10.7.7.7:80"])));
            cp.publish(want.clone());
            // A sidecar's stale answer may move the version once per round.
            for _ in 0..4 {
                drive(&mut cp, &pods, &mut clients);
            }
            assert_eq!(cp.converged(), 3, "seed {seed}");
            for (c, s) in clients.iter().zip(&scopes) {
                let got = c.current().unwrap();
                let set: Option<BTreeSet<String>> = s.as_ref().map(|s| s.iter().cloned().collect());
                let expect = set.map_or(want.clone(), |s| want.scoped(&s));
                assert_eq!(got.clusters, expect.clusters, "seed {seed}");
                assert_eq!(got.routes, expect.routes, "seed {seed}");
            }
        }
    }

    #[test]
    fn rendezvous_moves_a_quarter_and_mod_moves_most() {
        let keys: Vec<String> = (0..1_000).map(|i| format!("pod-{i}")).collect();
        let three: Vec<String> = (0..3).map(|i| format!("cp-{i}")).collect();
        let four: Vec<String> = (0..4).map(|i| format!("cp-{i}")).collect();
        let (rv, md) = reassignments(&keys, &three, &four);
        assert!((200..300).contains(&rv), "{rv}");
        assert!(md > 600, "{md}");
        let mut load = [0; 4];
        for k in &keys {
            load[rendezvous(k, &four)] += 1;
        }
        assert!(load.iter().all(|&l| (200..300).contains(&l)), "{load:?}");
    }

    #[test]
    fn subsets_are_stable_and_balanced() {
        let backends: Vec<String> = (0..20).map(|i| format!("b{i}")).collect();
        let mut uses: BTreeMap<String, usize> = BTreeMap::new();
        for client in 0..100 {
            let s = deterministic_subset(&backends, client, 5);
            assert_eq!(s, deterministic_subset(&backends, client, 5));
            assert_eq!(s.iter().collect::<BTreeSet<_>>().len(), 5);
            for b in s {
                *uses.entry(b).or_default() += 1;
            }
        }
        // 100 clients x 5 / 20 backends = 25 each, exactly.
        assert!(uses.values().all(|&u| u == 25), "{uses:?}");
    }
}
