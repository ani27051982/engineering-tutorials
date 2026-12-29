//! A history checker: was what the clients saw linearizable? Did each
//! session see its own writes, never go back in time, respect causality?
//!
//! Every client operation is recorded with its invocation and completion
//! times on the virtual clock and its outcome ([`HOp`]). Then:
//!
//! **Linearizability** ([`check_linearizable`]), for registers, key by key
//! (linearizability is *local*: a history is linearizable iff each key's is).
//! A Wing and Gong search with Lowe's memoisation, as in Knossos and
//! Porcupine: repeatedly pick an operation that may go next (no
//! unlinearized operation finished before it started), apply it to the
//! register model (a write sets the value, a read must return it), and
//! backtrack on a mismatch, remembering every `(set of linearized ops,
//! register value)` already explored. Three details make it exact and fast:
//!
//! * A write that **timed out** has an unknown outcome: it may take effect at
//!   any time after it started, or never. If no read ever returned its value
//!   it is dropped (never needed); if one did, it must have taken effect
//!   before that read returned, so that read's completion is its deadline.
//!   Treating a timeout as a failure would flag correct histories
//!   (`regression_timed_out_write_treated_as_failed`). A request refused
//!   with `Unavailable` sent nothing and is dropped.
//! * The history is cut at **quiescent points** (no operation in flight).
//!   Everything before such a point precedes everything after it in real
//!   time, so each segment is searched alone, carrying the set of register
//!   values it can end with. A violation is counted per segment; the next
//!   segment then starts from "any value".
//! * A search budget bounds the work; a segment that exceeds it is reported
//!   as unknown, never as a pass.
//!
//! **Session guarantees and causality** ([`check_sessions`]): replay the
//! history in time order, tracking per client the newest version (by
//! last-writer-wins timestamp) of each key it wrote, it read, and its
//! causal past (its own writes and reads plus, transitively, the causal past
//! of every write it read). A read is a violation of
//! read-your-writes / monotonic reads / causal consistency when it returns
//! an older version than the corresponding entry. It also counts **stale
//! reads**: a read older than a write that was acknowledged before the read
//! started.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{OpResult, Outcome};
use crate::version::{Ts, Val};
use std::collections::{BTreeMap, HashMap, HashSet};

/// Read or write.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HKind {
    /// A read of a register.
    Read,
    /// A write of a register.
    Write,
}

/// One operation in a history.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HOp {
    /// The client (process).
    pub client: u64,
    /// The key.
    pub key: String,
    /// Read or write.
    pub kind: HKind,
    /// When it was invoked.
    pub invoke: u64,
    /// When the client got the answer.
    pub complete: u64,
    /// How it ended.
    pub outcome: Outcome,
    /// A write: its unique id. A read: the id of the write it returned (0:
    /// the key had no value).
    pub write_id: u64,
    /// The timestamp of that write ([`Ts::ZERO`] for none).
    pub ts: Ts,
}

impl HOp {
    /// A history entry from a register request's result (None for CRDT
    /// operations and reads that returned siblings).
    pub fn from_result(r: &OpResult) -> Option<HOp> {
        let kind = match r.op {
            "get" => HKind::Read,
            "put" => HKind::Write,
            _ => return None,
        };
        if r.versions.len() > 1 || r.versions.iter().any(|v| !matches!(v.val, Val::Str(_))) {
            return None;
        }
        let (write_id, ts) = match (kind, r.versions.first()) {
            (HKind::Write, Some(v)) => (r.id, v.ts),
            (HKind::Write, None) => (r.id, Ts::ZERO),
            (HKind::Read, Some(v)) => (v.write_id, v.ts),
            (HKind::Read, None) => (0, Ts::ZERO),
        };
        Some(HOp {
            client: r.client,
            key: r.key.clone(),
            kind,
            invoke: r.start_us,
            complete: r.end_us,
            outcome: r.outcome,
            write_id,
            ts,
        })
    }

    /// A hand-written operation (for examples and tests).
    pub fn new(
        client: u64,
        key: &str,
        kind: HKind,
        invoke: u64,
        complete: u64,
        outcome: Outcome,
        write_id: u64,
    ) -> HOp {
        HOp {
            client,
            key: key.to_string(),
            kind,
            invoke,
            complete,
            outcome,
            write_id,
            ts: Ts {
                micros: write_id,
                node: 0,
            },
        }
    }
}

/// What the linearizability check found.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LinReport {
    /// Keys checked.
    pub keys: usize,
    /// Keys with at least one violation.
    pub keys_violating: usize,
    /// Operations checked (after dropping refused and unobserved ones).
    pub ops: usize,
    /// Segments searched.
    pub segments: usize,
    /// Segments with no valid linearization.
    pub violations: usize,
    /// Segments that exceeded the search budget.
    pub unknown: usize,
    /// Search states explored in total.
    pub states: u64,
    /// The first violation: key and the time its segment started.
    pub first_violation: Option<(String, u64)>,
}

impl LinReport {
    /// No violation and nothing unknown.
    pub fn linearizable(&self) -> bool {
        self.violations == 0 && self.unknown == 0
    }
}

#[derive(Debug, Clone, Copy)]
struct LOp {
    invoke: u64,
    ret: u64,
    write: bool,
    value: u64,
}

/// Register state during the search: a write id (0 = never written), or
/// "any" after a violation.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
enum St {
    Known(u64),
    Any,
}

/// Check a register history for linearizability, `budget` search states
/// per segment at most.
pub fn check_linearizable(history: &[HOp], budget: u64) -> LinReport {
    let mut by_key: BTreeMap<&str, Vec<&HOp>> = BTreeMap::new();
    for op in history {
        by_key.entry(op.key.as_str()).or_default().push(op);
    }
    let mut rep = LinReport {
        keys: by_key.len(),
        ..LinReport::default()
    };
    for (key, ops) in by_key {
        let lops = prepare(&ops);
        rep.ops += lops.len();
        let mut violated = false;
        let mut states = vec![St::Known(0)];
        for seg in segments(&lops) {
            rep.segments += 1;
            let (ends, explored, exhausted) = search(&seg, &states, budget);
            rep.states += explored;
            if exhausted {
                rep.unknown += 1;
                states = vec![St::Any];
            } else if ends.is_empty() {
                rep.violations += 1;
                violated = true;
                if rep.first_violation.is_none() {
                    rep.first_violation = Some((key.to_string(), seg[0].invoke));
                }
                states = vec![St::Any];
            } else {
                states = ends;
            }
        }
        rep.keys_violating += usize::from(violated);
    }
    rep
}

/// Drop what cannot matter and give timed-out writes their real deadline.
fn prepare(ops: &[&HOp]) -> Vec<LOp> {
    let mut first_seen: HashMap<u64, u64> = HashMap::new();
    for op in ops {
        if op.kind == HKind::Read && op.outcome == Outcome::Ok && op.write_id != 0 {
            let e = first_seen.entry(op.write_id).or_insert(u64::MAX);
            // The same "+ 1" as below: a read of zero length still ends after
            // it began, and the write it saw needs no earlier deadline.
            *e = (*e).min(op.complete.max(op.invoke + 1));
        }
    }
    let mut out = Vec::new();
    for op in ops {
        match (op.kind, op.outcome) {
            (HKind::Read, Outcome::Ok) => out.push(LOp {
                invoke: op.invoke,
                ret: op.complete,
                write: false,
                value: op.write_id,
            }),
            (HKind::Write, Outcome::Ok) => out.push(LOp {
                invoke: op.invoke,
                ret: op.complete,
                write: true,
                value: op.write_id,
            }),
            (HKind::Write, Outcome::Timeout) => {
                if let Some(&seen) = first_seen.get(&op.write_id) {
                    out.push(LOp {
                        invoke: op.invoke,
                        ret: seen,
                        write: true,
                        value: op.write_id,
                    });
                }
            }
            _ => {}
        }
    }
    // An operation that returns at the very instant another is invoked
    // precedes it, so every operation needs a return strictly after its
    // invocation (zero-latency operations get one microsecond).
    for o in &mut out {
        o.ret = o.ret.max(o.invoke + 1);
    }
    out.sort_by_key(|o| (o.invoke, o.ret));
    out
}

/// Cut at quiescent points: a new segment starts when an operation is
/// invoked at or after the moment every earlier one has returned.
fn segments(ops: &[LOp]) -> Vec<Vec<LOp>> {
    let mut out: Vec<Vec<LOp>> = Vec::new();
    let mut horizon = 0;
    for op in ops {
        if out.is_empty() || op.invoke >= horizon {
            out.push(Vec::new());
        }
        horizon = horizon.max(op.ret);
        out.last_mut().expect("pushed").push(*op);
    }
    out
}

/// Every register value a segment can end with, from any of the start
/// states. Returns (end states, states explored, budget exceeded).
fn search(seg: &[LOp], starts: &[St], budget: u64) -> (Vec<St>, u64, bool) {
    let n = seg.len();
    let words = n.div_ceil(64);
    let mut ends: Vec<St> = Vec::new();
    let mut seen: HashSet<(Vec<u64>, St)> = HashSet::new();
    let mut stack: Vec<(Vec<u64>, St, usize)> =
        starts.iter().map(|&s| (vec![0u64; words], s, 0)).collect();
    let mut explored = 0u64;
    while let Some((done, st, count)) = stack.pop() {
        if !seen.insert((done.clone(), st)) {
            continue;
        }
        explored += 1;
        if explored > budget {
            return (ends, explored, true);
        }
        if count == n {
            if !ends.contains(&st) {
                ends.push(st);
            }
            continue;
        }
        let is_done = |i: usize| done[i / 64] & (1 << (i % 64)) != 0;
        // Earliest return among the operations still to place.
        let horizon = (0..n)
            .filter(|&i| !is_done(i))
            .map(|i| seg[i].ret)
            .min()
            .unwrap_or(u64::MAX);
        for i in 0..n {
            // An operation invoked at or after some pending operation's
            // return must come after it (real-time order).
            if is_done(i) || seg[i].invoke >= horizon {
                continue;
            }
            let op = seg[i];
            let next = if op.write {
                Some(St::Known(op.value))
            } else {
                match st {
                    St::Any => Some(St::Known(op.value)),
                    St::Known(v) if v == op.value => Some(st),
                    St::Known(_) => None,
                }
            };
            if let Some(next) = next {
                let mut d = done.clone();
                d[i / 64] |= 1 << (i % 64);
                stack.push((d, next, count + 1));
            }
        }
    }
    (ends, explored, false)
}

/// What the session and causality checks found.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SessionReport {
    /// Successful reads checked.
    pub reads: usize,
    /// Reads older than a write acknowledged before the read started.
    pub stale_reads: usize,
    /// Reads older than the client's own acknowledged write.
    pub read_your_writes: usize,
    /// Reads older than what the client had already read.
    pub monotonic_reads: usize,
    /// Reads older than the client's causal past.
    pub causal: usize,
}

/// Check read-your-writes, monotonic reads, causal consistency and
/// staleness over a history (all keys, register ops only).
pub fn check_sessions(history: &[HOp]) -> SessionReport {
    // Acknowledged writes per key, by completion time, with a running max.
    let mut acked: BTreeMap<&str, Vec<(u64, Ts)>> = BTreeMap::new();
    for op in history {
        if op.kind == HKind::Write && op.outcome == Outcome::Ok {
            acked
                .entry(op.key.as_str())
                .or_default()
                .push((op.complete, op.ts));
        }
    }
    for list in acked.values_mut() {
        list.sort();
        let mut m = Ts::ZERO;
        for e in list.iter_mut() {
            m = m.max(e.1);
            e.1 = m;
        }
    }
    let committed_before = |key: &str, t: u64| -> Ts {
        acked.get(key).map_or(Ts::ZERO, |l| {
            let i = l.partition_point(|(c, _)| *c <= t);
            if i == 0 {
                Ts::ZERO
            } else {
                l[i - 1].1
            }
        })
    };
    // Events: (time, order, index). At equal times, completions (0) come
    // before invocations (1).
    let mut events: Vec<(u64, u8, usize)> = Vec::new();
    for (i, op) in history.iter().enumerate() {
        match op.kind {
            HKind::Write => {
                if matches!(op.outcome, Outcome::Ok | Outcome::Timeout) {
                    events.push((op.invoke, 1, i));
                }
                if op.outcome == Outcome::Ok {
                    events.push((op.complete, 0, i));
                }
            }
            HKind::Read => {
                if op.outcome == Outcome::Ok {
                    events.push((op.complete, 0, i));
                }
            }
        }
    }
    events.sort();
    type Map = BTreeMap<String, Ts>;
    let mut own: HashMap<u64, Map> = HashMap::new();
    let mut read: HashMap<u64, Map> = HashMap::new();
    let mut past: HashMap<u64, Map> = HashMap::new();
    let mut deps: HashMap<u64, Map> = HashMap::new();
    let raise = |m: &mut Map, k: &str, t: Ts| {
        let e = m.entry(k.to_string()).or_insert(Ts::ZERO);
        *e = (*e).max(t);
    };
    let get = |m: Option<&Map>, k: &str| m.and_then(|m| m.get(k)).copied().unwrap_or(Ts::ZERO);
    let mut rep = SessionReport::default();
    for (_, order, i) in events {
        let op = &history[i];
        match (op.kind, order) {
            (HKind::Write, 1) => {
                deps.insert(
                    op.write_id,
                    past.get(&op.client).cloned().unwrap_or_default(),
                );
            }
            (HKind::Write, _) => {
                raise(own.entry(op.client).or_default(), &op.key, op.ts);
                raise(past.entry(op.client).or_default(), &op.key, op.ts);
            }
            (HKind::Read, _) => {
                rep.reads += 1;
                let r = op.ts;
                rep.stale_reads += usize::from(r < committed_before(&op.key, op.invoke));
                rep.read_your_writes += usize::from(r < get(own.get(&op.client), &op.key));
                rep.monotonic_reads += usize::from(r < get(read.get(&op.client), &op.key));
                rep.causal += usize::from(r < get(past.get(&op.client), &op.key));
                raise(read.entry(op.client).or_default(), &op.key, r);
                let p = past.entry(op.client).or_default();
                raise(p, &op.key, r);
                if let Some(d) = deps.get(&op.write_id) {
                    for (k, t) in d {
                        raise(p, k, *t);
                    }
                }
            }
        }
    }
    rep
}

#[cfg(test)]
mod tests {
    use super::*;
    use HKind::{Read, Write};
    use Outcome::{Ok, Timeout, Unavailable};

    fn op(c: u64, kind: HKind, inv: u64, ret: u64, out: Outcome, v: u64) -> HOp {
        HOp::new(c, "x", kind, inv, ret, out, v)
    }

    #[test]
    fn overlapping_operations_may_go_either_way() {
        // w1 [0, 10], r [5, 15] reads 1: fine. A read [5, 15] reading 0
        // (before the write) is fine too: they overlap.
        for v in [0, 1] {
            let h = vec![op(1, Write, 0, 10, Ok, 1), op(2, Read, 5, 15, Ok, v)];
            assert!(check_linearizable(&h, 10_000).linearizable(), "v={v}");
        }
    }

    #[test]
    fn a_stale_read_after_a_completed_write_is_not_linearizable() {
        let h = vec![op(1, Write, 0, 10, Ok, 1), op(2, Read, 20, 30, Ok, 0)];
        let r = check_linearizable(&h, 10_000);
        assert_eq!((r.violations, r.keys_violating), (1, 1));
        assert_eq!(r.first_violation, Some(("x".into(), 20)));
    }

    #[test]
    fn an_operation_returning_when_another_starts_precedes_it() {
        // r1 [5, 10] sees 2; r2 invoked at exactly 10 sees 1 again. The
        // shared instant is ordering, not overlap: a violation.
        let h = vec![
            op(1, Write, 0, 1, Ok, 1),
            op(1, Write, 2, 30, Ok, 2),
            op(2, Read, 5, 10, Ok, 2),
            op(3, Read, 10, 12, Ok, 1),
        ];
        assert!(!check_linearizable(&h, 10_000).linearizable());
    }

    #[test]
    fn new_then_old_is_not_linearizable_even_while_the_write_is_open() {
        // The write is still in flight, a first read sees it, a later read
        // does not: no single point for the write explains both.
        let h = vec![
            op(1, Write, 0, 100, Ok, 1),
            op(2, Read, 10, 20, Ok, 1),
            op(3, Read, 30, 40, Ok, 0),
        ];
        assert_eq!(check_linearizable(&h, 10_000).violations, 1);
        // Reversed order (old, then new) is fine.
        let h = vec![
            op(1, Write, 0, 100, Ok, 1),
            op(2, Read, 10, 20, Ok, 0),
            op(3, Read, 30, 40, Ok, 1),
        ];
        assert!(check_linearizable(&h, 10_000).linearizable());
    }

    #[test]
    fn timed_out_writes_may_take_effect_late_or_never() {
        // Timed out at 1,000, first seen much later: linearizable.
        let h = vec![
            op(1, Write, 0, 1_000, Timeout, 1),
            op(2, Read, 2_000, 2_010, Ok, 0),
            op(2, Read, 5_000, 5_010, Ok, 1),
        ];
        assert!(check_linearizable(&h, 10_000).linearizable());
        // Never seen: dropped.
        let h = vec![
            op(1, Write, 0, 1_000, Timeout, 7),
            op(2, Read, 2_000, 2_010, Ok, 0),
        ];
        let r = check_linearizable(&h, 10_000);
        assert!(r.linearizable());
        assert_eq!(r.ops, 1);
        // Refused writes never happened, so reading them is a violation.
        let h = vec![
            op(1, Write, 0, 10, Unavailable, 3),
            op(2, Read, 20, 30, Ok, 3),
        ];
        assert_eq!(check_linearizable(&h, 10_000).violations, 1);
    }

    #[test]
    fn segments_carry_every_possible_end_state() {
        // Two concurrent writes, then a read that sees either: both fine,
        // because the segment can end with 1 or 2.
        for v in [1, 2] {
            let h = vec![
                op(1, Write, 0, 10, Ok, 1),
                op(2, Write, 0, 10, Ok, 2),
                op(3, Read, 20, 30, Ok, v),
            ];
            let r = check_linearizable(&h, 10_000);
            assert!(r.linearizable(), "v={v}");
            assert_eq!(r.segments, 2);
        }
    }

    #[test]
    fn the_budget_reports_unknown_not_pass() {
        let mut h = Vec::new();
        for i in 0..14 {
            h.push(op(i, Write, 0, 1_000, Ok, i + 1));
        }
        h.push(op(99, Read, 0, 1_000, Ok, 999));
        let r = check_linearizable(&h, 50);
        assert_eq!((r.unknown, r.linearizable()), (1, false));
    }

    #[test]
    fn session_checks_classify_each_anomaly() {
        let t = |m| Ts { micros: m, node: 0 };
        let mut h = vec![
            // Client 1 writes x=5 then reads x and gets 3: read-your-writes
            // (and stale, and causal).
            op(1, Write, 0, 10, Ok, 5),
            op(1, Read, 20, 30, Ok, 3),
            // Client 2 reads x=5 then x=3: monotonic reads.
            op(2, Read, 40, 50, Ok, 5),
            op(2, Read, 60, 70, Ok, 3),
        ];
        for o in &mut h {
            o.ts = t(o.write_id);
        }
        let r = check_sessions(&h);
        assert_eq!(r.reads, 3);
        assert_eq!(r.read_your_writes, 1);
        assert_eq!(r.monotonic_reads, 1);
        assert_eq!(r.stale_reads, 2);
        assert_eq!(r.causal, 2);
        // Causal only: client 3 writes photo, then post; client 4 reads the
        // post, then an older photo.
        let mut h = vec![
            HOp::new(3, "photo", Write, 0, 10, Ok, 7),
            HOp::new(3, "post", Write, 20, 30, Ok, 8),
            HOp::new(4, "post", Read, 40, 50, Ok, 8),
            HOp::new(4, "photo", Read, 60, 70, Ok, 0),
        ];
        h[3].ts = Ts::ZERO;
        let r = check_sessions(&h);
        assert_eq!((r.causal, r.read_your_writes, r.monotonic_reads), (1, 0, 0));
        assert_eq!(r.stale_reads, 1);
    }
}
