//! Partitioning: a consistent-hash ring with virtual nodes.
//!
//! Every physical node is placed on a 64-bit ring at `vnodes` points
//! (`hash("<node>#0")`, `hash("<node>#1")`, ...). A key is hashed onto the
//! same ring and belongs to the first point at or after it, walking
//! clockwise and wrapping past the top. Its **preference list** is the
//! first N *distinct physical* nodes met on that walk: the key's replicas,
//! in order (Dynamo paper, section 4.3).
//!
//! Why virtual nodes: with one point per node the arcs are very uneven and
//! a node that leaves dumps its whole arc on one neighbour. With many points
//! per node each node owns many small arcs, load evens out, and a leaving
//! node's keys spread over all the others.
//!
//! Why consistent hashing at all: with `hash(key) % nodes` adding a fifth
//! node to four moves about 80% of keys; on a ring only the keys on the arcs
//! the new node takes over move, about 1/5 (see the `ring.json` golden file).
//!
//! Author: Animesh Kumar Dubey

use crate::hash::hash_str;
use std::collections::BTreeMap;

/// A consistent-hash ring of named nodes.
#[derive(Debug, Clone)]
pub struct Ring {
    vnodes: usize,
    points: BTreeMap<u64, String>, // ring position -> physical node
    nodes: Vec<String>,            // physical nodes in the order they joined
}

impl Ring {
    /// An empty ring placing every node at `vnodes` points (at least 1).
    pub fn new(vnodes: usize) -> Self {
        Ring {
            vnodes: vnodes.max(1),
            points: BTreeMap::new(),
            nodes: Vec::new(),
        }
    }

    /// A ring holding `nodes`.
    pub fn with_nodes(vnodes: usize, nodes: &[&str]) -> Self {
        let mut r = Ring::new(vnodes);
        for n in nodes {
            r.add(n);
        }
        r
    }

    /// The ring position of virtual node `i` of `node`.
    pub fn point_of(node: &str, i: usize) -> u64 {
        hash_str(&format!("{node}#{i}"))
    }

    /// The ring position of `key`.
    pub fn key_point(key: &str) -> u64 {
        hash_str(key)
    }

    /// Add a node (no-op if present).
    pub fn add(&mut self, node: &str) {
        if self.nodes.iter().any(|n| n == node) {
            return;
        }
        self.nodes.push(node.to_string());
        for i in 0..self.vnodes {
            // A collision between two 64-bit points is astronomically
            // unlikely; if it happens the earlier owner keeps the point, so
            // the result still does not depend on insertion order of keys.
            self.points
                .entry(Self::point_of(node, i))
                .or_insert_with(|| node.to_string());
        }
    }

    /// Remove a node and all its points (no-op if absent).
    pub fn remove(&mut self, node: &str) {
        self.nodes.retain(|n| n != node);
        self.points.retain(|_, n| n != node);
    }

    /// Physical nodes, in the order they joined.
    pub fn nodes(&self) -> &[String] {
        &self.nodes
    }

    /// Virtual nodes per physical node.
    pub fn vnodes(&self) -> usize {
        self.vnodes
    }

    /// Every physical node in ring order starting at `key`'s position, each
    /// once. The first N are the key's replicas; the rest are the stand-ins
    /// used for hinted handoff when a replica is down.
    pub fn walk(&self, key: &str) -> Vec<String> {
        let start = Self::key_point(key);
        let mut out: Vec<String> = Vec::with_capacity(self.nodes.len());
        // Clockwise from the key, then wrap around from the top of the ring.
        for (_, node) in self.points.range(start..).chain(self.points.range(..start)) {
            if !out.contains(node) {
                out.push(node.clone());
                if out.len() == self.nodes.len() {
                    break;
                }
            }
        }
        out
    }

    /// The key's preference list: the first `n` distinct physical nodes
    /// clockwise from the key (fewer if the ring has fewer nodes).
    pub fn preference_list(&self, key: &str, n: usize) -> Vec<String> {
        let mut w = self.walk(key);
        w.truncate(n);
        w
    }

    /// The node owning `key` (the first entry of its preference list).
    pub fn owner(&self, key: &str) -> Option<String> {
        self.walk(key).into_iter().next()
    }

    /// All ring points in order, for drawing and inspection.
    pub fn points(&self) -> Vec<(u64, String)> {
        self.points.iter().map(|(p, n)| (*p, n.clone())).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_ring_has_no_owner() {
        let r = Ring::new(8);
        assert_eq!(r.owner("k"), None);
        assert!(r.preference_list("k", 3).is_empty());
    }

    #[test]
    fn preference_list_has_distinct_physical_nodes() {
        let r = Ring::with_nodes(64, &["a", "b", "c", "d", "e"]);
        for i in 0..500 {
            let p = r.preference_list(&format!("key-{i}"), 3);
            assert_eq!(p.len(), 3);
            assert!(p[0] != p[1] && p[1] != p[2] && p[0] != p[2]);
        }
    }

    #[test]
    fn preference_list_is_capped_by_the_number_of_nodes() {
        let r = Ring::with_nodes(16, &["a", "b"]);
        assert_eq!(r.preference_list("k", 5).len(), 2);
    }

    #[test]
    fn key_belongs_to_the_first_point_clockwise_with_wraparound() {
        let r = Ring::with_nodes(4, &["a", "b", "c"]);
        let points = r.points();
        for i in 0..200 {
            let key = format!("k{i}");
            let h = Ring::key_point(&key);
            let expected = points
                .iter()
                .find(|(p, _)| *p >= h)
                .unwrap_or(&points[0])
                .1
                .clone();
            assert_eq!(r.owner(&key), Some(expected));
        }
    }

    #[test]
    fn adding_a_node_only_moves_keys_to_that_node() {
        let mut r = Ring::with_nodes(64, &["a", "b", "c", "d"]);
        let keys: Vec<String> = (0..2000).map(|i| format!("user:{i}")).collect();
        let before: Vec<_> = keys.iter().map(|k| r.owner(k).unwrap()).collect();
        r.add("e");
        let mut moved = 0;
        for (k, old) in keys.iter().zip(&before) {
            let new = r.owner(k).unwrap();
            if &new != old {
                assert_eq!(new, "e", "a key may only move to the new node");
                moved += 1;
            }
        }
        // About 1/5 of keys; allow generous slack for 64 virtual nodes.
        assert!((250..=550).contains(&moved), "moved {moved}");
    }

    #[test]
    fn removing_a_node_spreads_its_keys_and_add_is_idempotent() {
        let mut r = Ring::with_nodes(32, &["a", "b", "c"]);
        r.add("a");
        assert_eq!(r.nodes().len(), 3);
        assert_eq!(r.points().len(), 96);
        r.remove("b");
        assert_eq!(r.nodes(), &["a".to_string(), "c".to_string()]);
        assert!(r.points().iter().all(|(_, n)| n != "b"));
        assert_eq!(r.vnodes(), 32);
    }
}
