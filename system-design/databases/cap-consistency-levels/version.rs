//! What a replica stores for a key, and how two copies are reconciled.
//!
//! Every write produces a [`Version`]: the value, a last-writer-wins
//! timestamp ([`Ts`]), a vector clock ([`VClock`]), the causal dependencies
//! a session client attached (see [`crate::session`]) and a unique write id
//! (so the history checker can tell which write a read returned).
//!
//! A replica keeps a list of versions per key, normally one. [`merge_into`]
//! is the single rule every path uses (writes, read repair, hinted handoff,
//! anti-entropy), and it depends on the [`Resolution`] the cluster runs:
//!
//! * **Last writer wins** (Cassandra's model): keep the version with the
//!   highest `(timestamp, node)`. Cheap and always one value, but a write
//!   with a lower timestamp is silently dropped, even if it happened later
//!   in real time (clock skew) or on the other side of a partition.
//! * **Vector clocks with siblings** (Dynamo's and early Riak's model): a
//!   version replaces another only if its writer had seen it
//!   ([`Version::has_seen`]). Concurrent versions are both kept as siblings
//!   and returned to the client, which must resolve them.
//! * **CRDT values** ([`Val::Counter`], [`Val::Set`]) are merged by their
//!   own join, whatever the resolution: never a conflict, never a sibling.
//!
//! The merge is idempotent and commutative: a duplicated or reordered
//! message leaves the same state (`regression_duplicate_and_reordered_writes_diverge`).
//!
//! Author: Animesh Kumar Dubey

use crate::crdt::{GCounter, OrSet};
use crate::rng::mix;
use std::collections::BTreeMap;
use std::sync::Arc;

/// Index of a node in the cluster.
pub type NodeId = usize;

/// A last-writer-wins timestamp: the coordinator's clock in microseconds,
/// with the node id as the tie-breaker. Ordered by `(micros, node)`.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Ts {
    /// Microseconds on the coordinator's (possibly skewed) clock.
    pub micros: u64,
    /// The coordinator, to break ties.
    pub node: u32,
}

impl Ts {
    /// The timestamp of "no value yet": older than every write.
    pub const ZERO: Ts = Ts { micros: 0, node: 0 };

    /// `micros.node`, the form used in HTTP answers and session tokens.
    pub fn encode(&self) -> String {
        format!("{}.{}", self.micros, self.node)
    }

    /// Parse [`Ts::encode`]'s form.
    pub fn parse(s: &str) -> Option<Ts> {
        let (m, n) = s.split_once('.')?;
        Some(Ts {
            micros: m.parse().ok()?,
            node: n.parse().ok()?,
        })
    }
}

/// How two vector clocks relate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Causality {
    /// Same clock.
    Equal,
    /// The first happened before the second.
    Before,
    /// The first happened after the second.
    After,
    /// Neither saw the other: a conflict.
    Concurrent,
}

/// A vector clock: one counter per actor (here, per client, so two
/// sequential writes from one session are ordered and blind writes from
/// two clients are concurrent).
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash)]
pub struct VClock(pub BTreeMap<u64, u64>);

impl VClock {
    /// The empty clock (descends from nothing but itself).
    pub fn new() -> Self {
        Self::default()
    }

    /// Set `actor`'s counter to `counter` if that is higher.
    pub fn bump(&mut self, actor: u64, counter: u64) {
        let e = self.0.entry(actor).or_insert(0);
        *e = (*e).max(counter);
    }

    /// The entry-wise maximum of two clocks (the clock of a merged context).
    pub fn merge(&mut self, other: &VClock) {
        for (&a, &c) in &other.0 {
            self.bump(a, c);
        }
    }

    /// Every entry of `other` is at most ours.
    pub fn descends(&self, other: &VClock) -> bool {
        other
            .0
            .iter()
            .all(|(a, c)| self.0.get(a).is_some_and(|mine| mine >= c))
    }

    /// Compare two clocks.
    pub fn compare(&self, other: &VClock) -> Causality {
        match (self.descends(other), other.descends(self)) {
            (true, true) => Causality::Equal,
            (true, false) => Causality::After,
            (false, true) => Causality::Before,
            (false, false) => Causality::Concurrent,
        }
    }

    /// Has the write with this dot (one actor's counter) been seen?
    pub fn covers(&self, dot: (u64, u64)) -> bool {
        self.0.get(&dot.0).is_some_and(|c| *c >= dot.1)
    }

    /// At most `max` entries of this clock: those in `keep` first, then the
    /// highest actors (the HTTP service numbers its writers in order, so
    /// those are the latest ones). A clock that forgot an old write can make
    /// an old copy look concurrent (a sibling too many); it can never make
    /// a write look seen that was not, so nothing is lost.
    pub fn bounded(&self, keep: &[u64], max: usize) -> VClock {
        let kept = keep.iter().filter_map(|a| self.0.get_key_value(a));
        let rest = self.0.iter().rev().filter(|(a, _)| !keep.contains(a));
        VClock(kept.chain(rest).take(max).map(|(a, c)| (*a, *c)).collect())
    }

    /// `actor:counter,...`, the form the HTTP service hands out.
    pub fn encode(&self) -> String {
        let parts: Vec<String> = self.0.iter().map(|(a, c)| format!("{a}:{c}")).collect();
        parts.join(",")
    }

    /// Parse [`VClock::encode`]'s form.
    pub fn parse(s: &str) -> Option<VClock> {
        let mut out = VClock::new();
        for part in s.split(',').filter(|p| !p.is_empty()) {
            let (a, c) = part.split_once(':')?;
            out.bump(a.parse().ok()?, c.parse().ok()?);
        }
        Some(out)
    }

    /// `{actor:counter,...}` for reports.
    pub fn render(&self) -> String {
        let parts: Vec<String> = self.0.iter().map(|(a, c)| format!("c{a}:{c}")).collect();
        format!("{{{}}}", parts.join(","))
    }
}

/// A stored value: a plain register, or a CRDT.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum Val {
    /// An opaque string (last-writer-wins or siblings).
    Str(String),
    /// A grow-only counter.
    Counter(GCounter),
    /// An observed-remove set.
    Set(OrSet),
}

impl Val {
    /// A short rendering for reports and HTTP answers.
    pub fn render(&self) -> String {
        match self {
            Val::Str(s) => s.clone(),
            Val::Counter(c) => c.value().to_string(),
            Val::Set(s) => format!("[{}]", s.elements().join(",")),
        }
    }

    fn is_crdt(&self) -> bool {
        !matches!(self, Val::Str(_))
    }
}

/// Causal dependencies attached to a write: key -> the version the writer
/// had seen. Shared, because every copy of a version carries them.
pub type Deps = Arc<BTreeMap<String, Ts>>;

/// One version of one key.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Version {
    /// The value.
    pub val: Val,
    /// Last-writer-wins timestamp.
    pub ts: Ts,
    /// Vector clock (used by [`Resolution::VectorClock`]).
    pub clock: VClock,
    /// This write's own entry in its clock: (client, counter).
    pub dot: Option<(u64, u64)>,
    /// What the writer's session had seen (empty without session tokens).
    pub deps: Deps,
    /// Unique id of the client write (0 for CRDT states, which merge).
    pub write_id: u64,
}

impl Version {
    /// A plain register version.
    pub fn register(value: &str, ts: Ts, clock: VClock, write_id: u64) -> Self {
        Version {
            val: Val::Str(value.to_string()),
            ts,
            clock,
            dot: None,
            deps: Arc::new(BTreeMap::new()),
            write_id,
        }
    }

    /// Had the writer of this version seen `other` (or is it the same
    /// write)? One look at `other`'s own entry is enough, and it stays right
    /// when a long clock has forgotten its oldest entries; without a dot the
    /// whole clocks are compared.
    pub fn has_seen(&self, other: &Version) -> bool {
        match other.dot {
            Some(dot) => self.clock.covers(dot),
            None => self.clock.descends(&other.clock),
        }
    }
}

/// How concurrent register versions are reconciled.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Resolution {
    /// Keep the highest timestamp (Cassandra).
    Lww,
    /// Keep every concurrent version as a sibling (Dynamo, Riak).
    VectorClock,
}

impl Resolution {
    /// `lww` or `vector-clock`.
    pub fn as_str(&self) -> &'static str {
        match self {
            Resolution::Lww => "lww",
            Resolution::VectorClock => "vector-clock",
        }
    }
}

/// Merge `incoming` into the versions held for one key. Returns true when
/// the held state changed. Idempotent and commutative: delivering the same
/// version twice, or two versions in either order, gives the same result.
pub fn merge_into(held: &mut Vec<Version>, incoming: &Version, mode: Resolution) -> bool {
    if incoming.val.is_crdt() {
        return merge_crdt(held, incoming);
    }
    match mode {
        Resolution::Lww => match held.first() {
            Some(h) if h.ts >= incoming.ts => false,
            _ => {
                held.clear();
                held.push(incoming.clone());
                true
            }
        },
        Resolution::VectorClock => {
            if held.iter().any(|h| h.has_seen(incoming)) {
                return false;
            }
            held.retain(|h| !incoming.has_seen(h));
            held.push(incoming.clone());
            // A stable order, so equal states compare (and hash) equal.
            held.sort_by_key(|v| (v.ts, v.write_id));
            true
        }
    }
}

fn merge_crdt(held: &mut Vec<Version>, incoming: &Version) -> bool {
    let Some(h) = held.first_mut() else {
        held.push(incoming.clone());
        return true;
    };
    let before = h.val.clone();
    match (&mut h.val, &incoming.val) {
        (Val::Counter(a), Val::Counter(b)) => a.merge(b),
        (Val::Set(a), Val::Set(b)) => a.merge(b),
        // A type change: the newer timestamp wins (not used by the lesson).
        _ => {
            if incoming.ts > h.ts {
                *h = incoming.clone();
            }
            return h.val != before;
        }
    }
    h.ts = h.ts.max(incoming.ts);
    h.val != before
}

/// Merge several replicas' answers into one reconciled list.
pub fn reconcile<'a>(
    answers: impl IntoIterator<Item = &'a [Version]>,
    mode: Resolution,
) -> Vec<Version> {
    let mut out = Vec::new();
    for a in answers {
        for v in a {
            merge_into(&mut out, v, mode);
        }
    }
    out
}

/// The newest timestamp among some versions ([`Ts::ZERO`] when empty).
pub fn newest(vs: &[Version]) -> Ts {
    vs.iter().map(|v| v.ts).max().unwrap_or(Ts::ZERO)
}

/// A digest of a key's held state: equal digests mean equal replicas (used
/// by read repair, the Merkle trees and the convergence check).
pub fn digest(vs: &[Version]) -> u64 {
    let mut h = 0x9E37_79B9u64;
    for v in vs {
        let part = match &v.val {
            Val::Str(_) => mix(v.write_id ^ (v.ts.micros << 7) ^ v.ts.node as u64),
            Val::Counter(c) => c
                .entries()
                .iter()
                .fold(0x51u64, |acc, (n, x)| mix(acc ^ ((*n as u64) << 40) ^ x)),
            // The dots and the context, not only the elements: two replicas
            // that show the same items under different adds are not equal
            // (a remove at one of them would leave the item at the other).
            Val::Set(s) => {
                let context = s.context();
                let dots = s
                    .tagged()
                    .flat_map(|(e, d)| [crate::rng::hash_str(e), d.0 as u64, d.1]);
                let seen = context.iter().flat_map(|(n, c)| [*n as u64, *c]);
                dots.chain([u64::MAX])
                    .chain(seen)
                    .fold(0x77u64, |acc, x| mix(acc ^ x))
            }
        };
        h = mix(h ^ part);
    }
    h
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(val: &str, micros: u64, node: u32, clock: &[(u64, u64)], id: u64) -> Version {
        Version::register(
            val,
            Ts { micros, node },
            VClock(clock.iter().copied().collect()),
            id,
        )
    }

    #[test]
    fn ts_orders_by_time_then_node_and_round_trips() {
        let a = Ts { micros: 5, node: 2 };
        let b = Ts { micros: 5, node: 3 };
        assert!(a < b && Ts::ZERO < a);
        assert_eq!(Ts::parse(&b.encode()), Some(b));
        assert_eq!(Ts::parse("x"), None);
    }

    #[test]
    fn vector_clock_comparison() {
        let a = VClock([(1, 2)].into_iter().collect());
        let b = VClock([(1, 2), (2, 1)].into_iter().collect());
        let c = VClock([(1, 1), (2, 3)].into_iter().collect());
        assert_eq!(a.compare(&b), Causality::Before);
        assert_eq!(b.compare(&a), Causality::After);
        assert_eq!(b.compare(&c), Causality::Concurrent);
        assert_eq!(a.compare(&a.clone()), Causality::Equal);
        let mut m = b.clone();
        m.merge(&c);
        assert_eq!(m.render(), "{c1:2,c2:3}");
    }

    #[test]
    fn lww_keeps_the_highest_timestamp_even_if_it_arrives_first() {
        let old = v("old", 10, 0, &[], 1);
        let new = v("new", 20, 1, &[], 2);
        let mut a = Vec::new();
        assert!(merge_into(&mut a, &new, Resolution::Lww));
        assert!(
            !merge_into(&mut a, &old, Resolution::Lww),
            "an older write must not replace a newer one"
        );
        assert!(
            !merge_into(&mut a, &new, Resolution::Lww),
            "a duplicate changes nothing"
        );
        assert_eq!(a, vec![new]);
    }

    #[test]
    fn vector_clocks_keep_concurrent_writes_as_siblings() {
        let base = v("base", 10, 0, &[(1, 1)], 1);
        let x = v("x", 20, 0, &[(1, 1), (2, 1)], 2); // client 2 read base
        let y = v("y", 15, 3, &[(1, 1), (3, 1)], 3); // client 3 read base
        let mut a = vec![base.clone()];
        assert!(merge_into(&mut a, &x, Resolution::VectorClock));
        assert!(merge_into(&mut a, &y, Resolution::VectorClock));
        assert_eq!(a.len(), 2, "x and y are concurrent: both kept");
        assert!(!merge_into(&mut a, &base, Resolution::VectorClock));
        // A write that saw both siblings replaces them.
        let z = v("z", 30, 1, &[(1, 1), (2, 1), (3, 1), (4, 1)], 4);
        assert!(merge_into(&mut a, &z, Resolution::VectorClock));
        assert_eq!(a, vec![z]);
        // Order does not matter.
        let one = reconcile(
            [&[x.clone()][..], &[y.clone()][..]],
            Resolution::VectorClock,
        );
        let two = reconcile([&[y][..], &[x][..]], Resolution::VectorClock);
        assert_eq!(one, two);
        assert_eq!(digest(&one), digest(&two));
    }

    #[test]
    fn crdt_values_merge_instead_of_conflicting() {
        let mut c1 = GCounter::new();
        c1.increment(0, 3);
        let mut c2 = GCounter::new();
        c2.increment(1, 4);
        let a = Version {
            val: Val::Counter(c1),
            ts: Ts { micros: 1, node: 0 },
            clock: VClock::new(),
            dot: None,
            deps: Arc::new(BTreeMap::new()),
            write_id: 0,
        };
        let mut b = a.clone();
        b.val = Val::Counter(c2);
        b.ts = Ts { micros: 2, node: 1 };
        for mode in [Resolution::Lww, Resolution::VectorClock] {
            let m = reconcile([&[a.clone()][..], &[b.clone()][..]], mode);
            assert_eq!(m.len(), 1);
            assert_eq!(m[0].val.render(), "7");
        }
        assert_eq!(newest(&[a.clone(), b.clone()]), Ts { micros: 2, node: 1 });
        assert_ne!(digest(&[a]), digest(&[b]));
    }

    #[test]
    fn a_bounded_clock_still_replaces_what_its_writer_saw() {
        let clock = VClock((1..=100).map(|a| (a, a)).collect());
        // Entry 2 belongs to a version the writer read: it must stay.
        let short = clock.bounded(&[2], 4);
        assert_eq!(short.encode(), "2:2,98:98,99:99,100:100");
        assert_eq!(VClock::parse(&short.encode()), Some(short.clone()));
        for bad in ["1", "1:x", "a:1", "1:-1"] {
            assert_eq!(VClock::parse(bad), None, "{bad}");
        }
        let written = |clock: VClock, actor: u64| Version {
            dot: Some((actor, actor)),
            clock,
            ..v("x", actor, 0, &[], actor)
        };
        let read = written(VClock((1..=2).map(|a| (a, a)).collect()), 2);
        let forgotten = written(VClock([(1, 1)].into_iter().collect()), 1);
        let new = written(short, 101);
        assert!(new.has_seen(&read), "although it forgot client 1");
        assert!(!new.has_seen(&forgotten), "a sibling too many, not a loss");
        assert!(!read.has_seen(&new));
    }
}
