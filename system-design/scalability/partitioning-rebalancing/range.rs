//! Range partitioning with dynamic split and merge (Bigtable tablets, HBase
//! regions, CockroachDB ranges work this way).
//!
//! Keys are kept in order and the key space is cut into contiguous ranges.
//! A range starts empty and **splits** when it grows past `max_keys` (at its
//! median key) or when it serves more than `max_load` requests in a window
//! (at its **load median**, the key that has half the window's requests on
//! each side). Small, cold neighbours **merge** back. A rebalance moves whole
//! ranges between nodes.
//!
//! What range partitioning buys: a range scan (`user:001000` to
//! `user:001100`) touches one or two ranges instead of every partition. What
//! it costs: keys that arrive in order (timestamps, auto-increment ids) all
//! land in the last range, so one node takes every write however many
//! splits happen ([`RangeTable::end_window`] reports it), and one very hot
//! key cannot be split at all (it is reported as [`RangeEvent::HotKey`]; the
//! fix is key splitting, in [`crate::hotkey`]).
//!
//! Author: Animesh Kumar Dubey

use crate::schemes::Node;
use std::collections::{BTreeMap, BTreeSet};

/// One range `[start, next range's start)`.
#[derive(Debug, Clone)]
pub struct Range {
    /// Stable id (new ids for both halves of a split are not needed: the
    /// lower half keeps the id, the upper half gets a new one).
    pub id: u64,
    /// Inclusive lower bound; the first range starts at `""`.
    pub start: String,
    /// The node that serves the range.
    pub node: Node,
    /// The keys stored in the range.
    pub keys: BTreeSet<String>,
    /// Requests served in the current window.
    pub load: u64,
    hits: BTreeMap<String, u64>,
}

/// What a window or an insert did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RangeEvent {
    /// A range grew past `max_keys` and split at `at`.
    SizeSplit {
        /// The range that split.
        range: u64,
        /// First key of the new upper range.
        at: String,
    },
    /// A range served more than `max_load` and split at its load median;
    /// the upper half moved to `to`.
    LoadSplit {
        /// The range that split.
        range: u64,
        /// First key of the new upper range.
        at: String,
        /// Requests in the window on each side of the split.
        loads: (u64, u64),
        /// Node the upper half moved to.
        to: Node,
    },
    /// A range is hot because of one key: splitting cannot help.
    HotKey {
        /// The range.
        range: u64,
        /// The key.
        key: String,
        /// Share of the range's requests on that key, percent.
        share_pct: u64,
    },
    /// Two neighbours merged.
    Merge {
        /// The range that absorbed its upper neighbour.
        into: u64,
        /// The neighbour.
        from: u64,
        /// Keys that had to move so both halves sat on one node.
        keys_moved: usize,
    },
}

/// The ordered list of ranges.
#[derive(Debug, Clone)]
pub struct RangeTable {
    ranges: Vec<Range>,
    next_id: u64,
    /// Split a range that holds more keys than this.
    pub max_keys: usize,
    /// Split a range that serves more requests than this in one window.
    pub max_load: u64,
}

impl RangeTable {
    /// One range covering every key, on `node`.
    pub fn new(node: Node, max_keys: usize, max_load: u64) -> Self {
        RangeTable {
            ranges: vec![Range {
                id: 1,
                start: String::new(),
                node,
                keys: BTreeSet::new(),
                load: 0,
                hits: BTreeMap::new(),
            }],
            next_id: 2,
            max_keys,
            max_load,
        }
    }

    /// The ranges, in key order.
    pub fn ranges(&self) -> &[Range] {
        &self.ranges
    }

    /// Index of the range that holds `key`, and the comparisons the binary
    /// search took.
    pub fn find(&self, key: &str) -> (usize, u64) {
        let (mut lo, mut hi, mut cmps) = (0usize, self.ranges.len(), 0u64);
        // Last range whose start <= key.
        while lo + 1 < hi {
            let mid = (lo + hi) / 2;
            cmps += 1;
            if self.ranges[mid].start.as_str() <= key {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        (lo, cmps.max(1))
    }

    /// Ranges a scan of `[from, to]` touches.
    pub fn ranges_for_scan(&self, from: &str, to: &str) -> usize {
        let (a, _) = self.find(from);
        let (b, _) = self.find(to);
        b - a + 1
    }

    fn split_at(&mut self, i: usize, at: String) -> usize {
        let upper_keys = self.ranges[i].keys.split_off(&at);
        let upper_hits = self.ranges[i].hits.split_off(&at);
        let upper_load: u64 = upper_hits.values().sum();
        self.ranges[i].load -= upper_load.min(self.ranges[i].load);
        let upper = Range {
            id: self.next_id,
            start: at,
            node: self.ranges[i].node,
            keys: upper_keys,
            load: upper_load,
            hits: upper_hits,
        };
        self.next_id += 1;
        self.ranges.insert(i + 1, upper);
        i + 1
    }

    /// Store `key`; split its range if it grew past `max_keys`.
    pub fn insert(&mut self, key: &str) -> Option<RangeEvent> {
        let (i, _) = self.find(key);
        self.ranges[i].keys.insert(key.to_string());
        if self.ranges[i].keys.len() <= self.max_keys {
            return None;
        }
        let at = self.ranges[i]
            .keys
            .iter()
            .nth(self.ranges[i].keys.len() / 2)
            .cloned()
            .expect("median");
        let id = self.ranges[i].id;
        self.split_at(i, at.clone());
        Some(RangeEvent::SizeSplit { range: id, at })
    }

    /// Delete `key` (merges happen in [`RangeTable::merge_cold`]).
    pub fn remove(&mut self, key: &str) {
        let (i, _) = self.find(key);
        self.ranges[i].keys.remove(key);
    }

    /// Count one request for `key` in the current window.
    pub fn record(&mut self, key: &str) {
        let (i, _) = self.find(key);
        let r = &mut self.ranges[i];
        r.load += 1;
        *r.hits.entry(key.to_string()).or_insert(0) += 1;
    }

    /// Requests per node in the current window (index = node id).
    pub fn node_loads(&self, nodes: &[Node]) -> Vec<u64> {
        let mut l = vec![0u64; nodes.iter().max().map_or(0, |m| m + 1)];
        for r in &self.ranges {
            l[r.node] += r.load;
        }
        l
    }

    /// Keys per node (index = node id).
    pub fn node_keys(&self, nodes: &[Node]) -> Vec<usize> {
        let mut l = vec![0usize; nodes.iter().max().map_or(0, |m| m + 1)];
        for r in &self.ranges {
            l[r.node] += r.keys.len();
        }
        l
    }

    /// Close a load window: split every range that served more than
    /// `max_load` at its load median and move the upper half to the node
    /// with the least load (among `nodes`); report ranges where one key has
    /// more than half of the load. The window's counters are kept for the
    /// caller to read: call [`RangeTable::reset_window`] before the next.
    pub fn end_window(&mut self, nodes: &[Node]) -> Vec<RangeEvent> {
        let mut events = Vec::new();
        let mut i = 0;
        while i < self.ranges.len() {
            let r = &self.ranges[i];
            if r.load <= self.max_load || r.hits.is_empty() {
                i += 1;
                continue;
            }
            let (top_key, top) = r
                .hits
                .iter()
                .max_by_key(|(k, v)| (**v, std::cmp::Reverse((*k).clone())))
                .map(|(k, v)| (k.clone(), *v))
                .expect("hits");
            if top * 2 > r.load {
                events.push(RangeEvent::HotKey {
                    range: r.id,
                    key: top_key,
                    share_pct: top * 100 / r.load,
                });
                i += 1;
                continue;
            }
            // Load median: the first key at which the running sum reaches
            // half the load. Cut before or after that key, whichever leaves
            // the less busy bigger half; both sides must hold a key.
            let half = r.load.div_ceil(2);
            let mut below = 0;
            let mut at = None;
            let keys: Vec<(&String, &u64)> = r.hits.iter().collect();
            for (j, (_, v)) in keys.iter().enumerate() {
                let with = below + **v;
                if with >= half {
                    let before = below.max(r.load - below);
                    let after = with.max(r.load - with);
                    let cut = if j + 1 == keys.len() || (j > 0 && before < after) {
                        j
                    } else {
                        j + 1
                    };
                    at = Some(keys[cut].0.clone());
                    break;
                }
                below = with;
            }
            let at = at.expect("split point");
            if at <= r.start {
                i += 1;
                continue;
            }
            let id = r.id;
            let upper = self.split_at(i, at.clone());
            let loads = (self.ranges[i].load, self.ranges[upper].load);
            let node_load = self.node_loads(nodes);
            let to = *nodes
                .iter()
                .min_by_key(|&&n| (node_load[n], n))
                .expect("a node");
            self.ranges[upper].node = to;
            events.push(RangeEvent::LoadSplit {
                range: id,
                at,
                loads,
                to,
            });
            i += 2;
        }
        events
    }

    /// Reset the window's load counters.
    pub fn reset_window(&mut self) {
        for r in &mut self.ranges {
            r.load = 0;
            r.hits.clear();
        }
    }

    /// Merge neighbours whose combined size is under `max_keys / 4` and that
    /// served at most `max_load / 10` requests together in the window. The
    /// upper range's keys move to the lower range's node if they differ.
    pub fn merge_cold(&mut self) -> Vec<RangeEvent> {
        let mut events = Vec::new();
        let mut i = 0;
        while i + 1 < self.ranges.len() {
            let (a, b) = (&self.ranges[i], &self.ranges[i + 1]);
            if a.keys.len() + b.keys.len() < self.max_keys / 4
                && a.load + b.load <= self.max_load / 10
            {
                let b = self.ranges.remove(i + 1);
                let keys_moved = if b.node != self.ranges[i].node {
                    b.keys.len()
                } else {
                    0
                };
                let a = &mut self.ranges[i];
                a.keys.extend(b.keys);
                a.load += b.load;
                for (k, v) in b.hits {
                    *a.hits.entry(k).or_insert(0) += v;
                }
                events.push(RangeEvent::Merge {
                    into: a.id,
                    from: b.id,
                    keys_moved,
                });
            } else {
                i += 1;
            }
        }
        events
    }

    /// Deal the ranges over `nodes` in order (range `i` on `nodes[i % n]`).
    pub fn assign_round_robin(&mut self, nodes: &[Node]) {
        for (i, r) in self.ranges.iter_mut().enumerate() {
            r.node = nodes[i % nodes.len()];
        }
    }

    /// Add `node`: move whole ranges onto it, each time from the node with
    /// the most keys, until one more range would put it above the mean.
    /// Returns the keys moved.
    pub fn add_node(&mut self, node: Node) -> usize {
        let mut nodes: Vec<Node> = self.ranges.iter().map(|r| r.node).collect();
        nodes.push(node);
        nodes.sort_unstable();
        nodes.dedup();
        let total: usize = self.ranges.iter().map(|r| r.keys.len()).sum();
        let mean = total / nodes.len();
        let mut moved = 0;
        loop {
            let keys = self.node_keys(&nodes);
            let donor = *nodes
                .iter()
                .filter(|&&n| n != node)
                .max_by_key(|&&n| (keys[n], usize::MAX - n))
                .expect("donor");
            let Some(i) = (0..self.ranges.len())
                .rev()
                .find(|&i| self.ranges[i].node == donor)
            else {
                break;
            };
            let size = self.ranges[i].keys.len();
            if keys[node] + size > mean + size / 2 {
                break;
            }
            self.ranges[i].node = node;
            moved += size;
        }
        moved
    }

    /// Remove `node`: each of its ranges goes to the node with the fewest
    /// keys. Returns the keys moved.
    pub fn remove_node(&mut self, node: Node) -> usize {
        let mut nodes: Vec<Node> = self.ranges.iter().map(|r| r.node).collect();
        nodes.sort_unstable();
        nodes.dedup();
        nodes.retain(|&n| n != node);
        let mut moved = 0;
        for i in 0..self.ranges.len() {
            if self.ranges[i].node != node {
                continue;
            }
            let keys = self.node_keys(&nodes);
            let to = *nodes
                .iter()
                .min_by_key(|&&n| (keys[n], n))
                .expect("another node");
            moved += self.ranges[i].keys.len();
            self.ranges[i].node = to;
        }
        moved
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key(i: usize) -> String {
        format!("user:{i:06}")
    }

    #[test]
    fn ranges_split_by_size_and_stay_ordered() {
        let mut t = RangeTable::new(0, 100, u64::MAX);
        let mut splits = 0;
        for i in 0..1_000 {
            if t.insert(&key(i)).is_some() {
                splits += 1;
            }
        }
        assert_eq!(t.ranges().len(), splits + 1);
        assert!(t.ranges().iter().all(|r| r.keys.len() <= 100));
        assert!(t.ranges().windows(2).all(|w| w[0].start < w[1].start));
        for i in (0..1_000).step_by(37) {
            let (r, _) = t.find(&key(i));
            assert!(t.ranges()[r].keys.contains(&key(i)));
        }
        assert_eq!(
            t.ranges_for_scan(&key(100), &key(150)),
            1 + usize::from(t.find(&key(100)).0 != t.find(&key(150)).0)
        );
    }

    #[test]
    fn a_hot_range_splits_at_its_load_median_and_half_moves() {
        let mut t = RangeTable::new(0, 10_000, 1_000);
        for i in 0..1_000 {
            t.insert(&key(i));
        }
        // Keys 0..10 get 1,200 requests, all on node 0.
        for r in 0..1_200 {
            t.record(&key(r % 10));
        }
        let ev = t.end_window(&[0, 1]);
        match &ev[0] {
            RangeEvent::LoadSplit { at, loads, to, .. } => {
                assert_eq!(at, &key(5));
                assert_eq!(*loads, (600, 600));
                assert_eq!(*to, 1);
            }
            e => panic!("{e:?}"),
        }
    }

    #[test]
    fn a_load_split_cuts_on_the_better_side_of_the_median_key() {
        let mut t = RangeTable::new(0, 10_000, 99);
        for (k, n) in [("a", 49), ("b", 50), ("c", 1)] {
            t.insert(k);
            (0..n).for_each(|_| t.record(k));
        }
        let ev = t.end_window(&[0, 1]);
        match &ev[0] {
            RangeEvent::LoadSplit { at, loads, .. } => {
                assert_eq!((at.as_str(), *loads), ("b", (49, 51)));
            }
            e => panic!("{e:?}"),
        }
        // The counters stay readable until the caller resets them.
        assert_eq!(t.node_loads(&[0, 1]), vec![49, 51]);
        t.reset_window();
        assert_eq!(t.node_loads(&[0, 1]), vec![0, 0]);
    }

    #[test]
    fn one_hot_key_is_reported_not_split() {
        let mut t = RangeTable::new(0, 10_000, 100);
        for i in 0..100 {
            t.insert(&key(i));
        }
        for r in 0..300 {
            t.record(&key(if r % 3 == 0 { r % 50 } else { 7 }));
        }
        let ev = t.end_window(&[0, 1]);
        assert!(
            matches!(&ev[0], RangeEvent::HotKey { key: k, .. } if k == &key(7)),
            "{ev:?}"
        );
        assert_eq!(t.ranges().len(), 1);
    }

    #[test]
    fn cold_small_neighbours_merge() {
        let mut t = RangeTable::new(0, 100, 1_000);
        for i in 0..400 {
            t.insert(&key(i));
        }
        let before = t.ranges().len();
        for i in 0..400 {
            if i % 20 != 0 {
                t.remove(&key(i));
            }
        }
        let ev = t.merge_cold();
        assert!(!ev.is_empty());
        assert!(t.ranges().len() < before);
        assert_eq!(t.ranges().iter().map(|r| r.keys.len()).sum::<usize>(), 20);
    }

    #[test]
    fn adding_a_node_moves_whole_ranges_onto_it() {
        let mut t = RangeTable::new(0, 100, u64::MAX);
        for i in 0..4_000 {
            t.insert(&key(i));
        }
        t.assign_round_robin(&[0, 1, 2, 3]);
        let moved = t.add_node(4);
        let k = t.node_keys(&[0, 1, 2, 3, 4]);
        assert_eq!(moved, k[4]);
        assert!(k[4] >= 700 && k[4] <= 900, "{k:?}");
        let moved = t.remove_node(2);
        assert_eq!(t.node_keys(&[0, 1, 2, 3, 4])[2], 0);
        assert!(moved > 0);
    }
}
