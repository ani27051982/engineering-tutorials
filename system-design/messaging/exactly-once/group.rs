//! Consumer groups: which member owns which input partition, and what
//! moves when the membership changes.
//!
//! Dedupe state must be partitioned **exactly like the input**: the inbox
//! rows for partition 3 are needed by whoever reads partition 3. When a
//! rebalance moves partition 3 from consumer A to consumer B, the state
//! has to move with it (in Kafka Streams the state store is restored from
//! its changelog topic before B processes anything; with a shared database
//! the shard simply stays where it is and B reads it). Keeping the inbox on
//! the consumer instance (memory or local disk) instead looks fine until the first
//! rebalance: B starts from the last committed offset, sees messages that A
//! already applied but had not committed, finds an empty inbox, and applies
//! them again ([`StateLocation::ConsumerLocal`], worked example 6).
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;

/// Where a consumer keeps its dedupe state.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StateLocation {
    /// Partitioned with the input and moved on rebalance (a state store per
    /// partition, restored from a changelog, or a shard in a shared database).
    WithPartition,
    /// Kept by the consumer instance (in memory or on its local disk, so it
    /// survives a restart of that instance), keyed by message id, and never
    /// moved to another instance.
    ConsumerLocal,
}

impl StateLocation {
    /// The name.
    pub fn as_str(&self) -> &'static str {
        match self {
            StateLocation::WithPartition => "with_partition",
            StateLocation::ConsumerLocal => "consumer_local",
        }
    }
}

/// Range assignment: partitions split into contiguous runs, members in
/// name order, the first `partitions % members` members get one extra.
pub fn range_assign(partitions: u32, members: &[String]) -> BTreeMap<String, Vec<u32>> {
    let mut names: Vec<&String> = members.iter().collect();
    names.sort();
    let mut out: BTreeMap<String, Vec<u32>> = BTreeMap::new();
    if names.is_empty() {
        return out;
    }
    let n = names.len() as u32;
    let (base, extra) = (partitions / n, partitions % n);
    let mut next = 0;
    for (i, m) in names.iter().enumerate() {
        let take = base + u32::from((i as u32) < extra);
        out.insert((*m).clone(), (next..next + take).collect());
        next += take;
    }
    out
}

/// One partition changing owner.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Move {
    /// The partition.
    pub partition: u32,
    /// Old owner (`None` if unowned).
    pub from: Option<String>,
    /// New owner.
    pub to: Option<String>,
}

/// The owner of each partition.
pub fn owners(a: &BTreeMap<String, Vec<u32>>) -> BTreeMap<u32, String> {
    a.iter()
        .flat_map(|(m, ps)| ps.iter().map(move |p| (*p, m.clone())))
        .collect()
}

/// Partitions whose owner differs between two assignments.
pub fn moves(before: &BTreeMap<String, Vec<u32>>, after: &BTreeMap<String, Vec<u32>>) -> Vec<Move> {
    let (b, a) = (owners(before), owners(after));
    let mut parts: Vec<u32> = b.keys().chain(a.keys()).copied().collect();
    parts.sort();
    parts.dedup();
    parts
        .into_iter()
        .filter(|p| b.get(p) != a.get(p))
        .map(|p| Move {
            partition: p,
            from: b.get(&p).cloned(),
            to: a.get(&p).cloned(),
        })
        .collect()
}

/// A consumer group: members, the current assignment and its generation.
#[derive(Debug, Clone)]
pub struct ConsumerGroup {
    /// Input partitions.
    pub partitions: u32,
    /// The current assignment.
    pub assignment: BTreeMap<String, Vec<u32>>,
    /// Bumped by every rebalance; a commit from an older generation is refused.
    pub generation: u32,
}

impl ConsumerGroup {
    /// A group with these members.
    pub fn new(partitions: u32, members: &[String]) -> Self {
        ConsumerGroup {
            partitions,
            assignment: range_assign(partitions, members),
            generation: 1,
        }
    }

    /// Change the membership; returns the partitions that moved.
    pub fn rebalance(&mut self, members: &[String]) -> Vec<Move> {
        let next = range_assign(self.partitions, members);
        let m = moves(&self.assignment, &next);
        self.assignment = next;
        self.generation += 1;
        m
    }

    /// The owner of a partition.
    pub fn owner(&self, p: u32) -> Option<&str> {
        self.assignment
            .iter()
            .find(|(_, ps)| ps.contains(&p))
            .map(|(m, _)| m.as_str())
    }

    /// Whether a commit made in `generation` is still accepted.
    pub fn accepts(&self, generation: u32) -> bool {
        generation == self.generation
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn names(n: &[&str]) -> Vec<String> {
        n.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn range_assignment_and_moves() {
        let a = range_assign(4, &names(&["c-1", "c-0"]));
        assert_eq!(a["c-0"], vec![0, 1]);
        assert_eq!(a["c-1"], vec![2, 3]);
        let b = range_assign(4, &names(&["c-0"]));
        assert_eq!(b["c-0"], vec![0, 1, 2, 3]);
        let m = moves(&a, &b);
        assert_eq!(m.len(), 2);
        assert_eq!(m[0].partition, 2);
        assert_eq!(
            (m[0].from.as_deref(), m[0].to.as_deref()),
            (Some("c-1"), Some("c-0"))
        );
        let c = range_assign(5, &names(&["a", "b"]));
        assert_eq!((c["a"].len(), c["b"].len()), (3, 2));
        assert!(range_assign(3, &[]).is_empty());
    }

    #[test]
    fn group_generations() {
        let mut g = ConsumerGroup::new(4, &names(&["c-0", "c-1"]));
        assert_eq!(g.owner(3), Some("c-1"));
        let gen = g.generation;
        let moved = g.rebalance(&names(&["c-0"]));
        assert_eq!(moved.len(), 2);
        assert_eq!(g.owner(3), Some("c-0"));
        assert!(
            !g.accepts(gen),
            "a commit from the old generation is refused"
        );
        assert!(g.accepts(g.generation));
        assert_eq!(StateLocation::ConsumerLocal.as_str(), "consumer_local");
    }
}
