//! Data partitioning by home region: which region owns the writes of a key.
//!
//! Keys are grouped: every key of one user (`user:{id}:...`) is one group,
//! so a user's data moves as a unit; a username (`uname:{name}`) is its own
//! group; anything else falls into one of 64 hash shards. Each group has a
//! home region and an epoch. With the home-region strategy only the home
//! accepts writes for the group; the others forward to it.
//!
//! The directory is control-plane data: small, rarely written and read on
//! every request. Production systems keep it in a strongly consistent store
//! (a consensus group) and cache it in every region; the lesson keeps one
//! copy that every region sees at once.
//!
//! **Moving a user** (rebalancing when users relocate) is done safely by
//! [`crate::geo::Geo::start_move`]: fence the old home (it refuses new
//! writes for the group), wait until the new home has applied every write
//! the old home made, then flip the home and bump the epoch. A naive flip
//! without the wait loses the writes still in flight.
//!
//! **Fences.** When a home region dies before it shipped some acknowledged
//! writes and its groups are failed over, those writes must never come back
//! (other regions have moved on without them). A fence records "writes of
//! region `r` with sequence numbers in `(s, t]` are void for this group",
//! where `s` is what the new home had applied from `r` and `t` the last
//! write `r` made before it died; every region discards them on arrival.
//! They are the data the RPO counts. Writes `r` makes after it is given a
//! group back are above `t` and stay valid.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::hash_str;
use crate::store::N;
use std::collections::BTreeMap;

/// Hash shards for keys that do not belong to a user.
pub const SHARDS: u64 = 64;

/// The group of a key.
pub fn group_of(key: &str) -> String {
    if let Some(rest) = key.strip_prefix("user:") {
        let id = rest.split(':').next().unwrap_or("");
        return format!("user:{id}");
    }
    if key.starts_with("uname:") {
        return key.to_string();
    }
    format!("shard:{}", hash_str(key) % SHARDS)
}

/// The home a group has before anyone assigns one: by hash.
pub fn default_home(group: &str) -> usize {
    (hash_str(group) % N as u64) as usize
}

/// A move in progress.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Move {
    /// The new home.
    pub to: usize,
    /// The old home's log position when it was fenced: the new home must
    /// have applied up to here.
    pub fence_seq: u64,
    /// When the move started.
    pub started_us: u64,
}

/// One group's placement.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Group {
    /// The region that owns its writes.
    pub home: usize,
    /// Bumped on every change of home.
    pub epoch: u64,
    /// A move in progress (writes are refused until it completes).
    pub moving: Option<Move>,
    /// Void writes: (region, last valid sequence number, last void one).
    pub fences: Vec<(usize, u64, u64)>,
}

/// The placement of every group that has one.
#[derive(Debug, Clone, Default)]
pub struct Directory {
    groups: BTreeMap<String, Group>,
}

impl Directory {
    /// An empty directory (every group at its default home).
    pub fn new() -> Self {
        Directory::default()
    }

    /// The group's placement.
    pub fn group(&self, group: &str) -> Group {
        self.groups.get(group).cloned().unwrap_or(Group {
            home: default_home(group),
            epoch: 0,
            moving: None,
            fences: Vec::new(),
        })
    }

    fn entry(&mut self, group: &str) -> &mut Group {
        let g = self.group(group);
        self.groups.entry(group.to_string()).or_insert(g)
    }

    /// The home of `key`'s group.
    pub fn home_of(&self, key: &str) -> usize {
        self.group(&group_of(key)).home
    }

    /// Place a group (initial assignment, before it has data).
    pub fn assign(&mut self, group: &str, home: usize) {
        self.entry(group).home = home;
    }

    /// Change the home now and bump the epoch.
    pub fn flip(&mut self, group: &str, to: usize) -> u64 {
        let g = self.entry(group);
        g.home = to;
        g.epoch += 1;
        g.moving = None;
        g.epoch
    }

    /// Mark a move as started.
    pub fn begin_move(&mut self, group: &str, m: Move) {
        self.entry(group).moving = Some(m);
    }

    /// Void the writes of `region` numbered `last_valid_seq + 1 ..=
    /// last_void_seq` for this group.
    pub fn fence(&mut self, group: &str, region: usize, last_valid_seq: u64, last_void_seq: u64) {
        if last_void_seq > last_valid_seq {
            self.entry(group)
                .fences
                .push((region, last_valid_seq, last_void_seq));
        }
    }

    /// Is a write by `origin` with sequence number `seq` to `key` void?
    pub fn is_fenced(&self, key: &str, origin: usize, seq: u64) -> bool {
        match self.groups.get(&group_of(key)) {
            Some(g) => g
                .fences
                .iter()
                .any(|&(r, s, t)| r == origin && seq > s && seq <= t),
            None => false,
        }
    }

    /// Groups with a move in progress.
    pub fn moving(&self) -> Vec<(String, Move)> {
        self.groups
            .iter()
            .filter_map(|(k, g)| g.moving.map(|m| (k.clone(), m)))
            .collect()
    }

    /// Groups explicitly placed at `home` (users and anything moved).
    pub fn groups_at(&self, home: usize) -> Vec<String> {
        self.groups
            .iter()
            .filter(|(_, g)| g.home == home)
            .map(|(k, _)| k.clone())
            .collect()
    }

    /// Number of explicitly placed groups per home region.
    pub fn counts(&self) -> [usize; N] {
        let mut c = [0; N];
        for g in self.groups.values() {
            c[g.home] += 1;
        }
        c
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_group_by_user_name_or_shard() {
        assert_eq!(group_of("user:42:profile"), "user:42");
        assert_eq!(group_of("user:42:likes"), "user:42");
        assert_eq!(group_of("uname:alice"), "uname:alice");
        assert!(group_of("post:7:likes").starts_with("shard:"));
        assert_eq!(group_of("post:7:likes"), group_of("post:7:likes"));
    }

    #[test]
    fn assign_flip_move_and_fence() {
        let mut d = Directory::new();
        let g0 = d.group("user:1");
        assert_eq!((g0.epoch, g0.home), (0, default_home("user:1")));
        d.assign("user:1", 1);
        assert_eq!(d.home_of("user:1:profile"), 1);
        d.begin_move(
            "user:1",
            Move {
                to: 2,
                fence_seq: 10,
                started_us: 5,
            },
        );
        assert_eq!(d.moving().len(), 1);
        assert_eq!(d.flip("user:1", 2), 1);
        assert!(d.moving().is_empty());
        assert_eq!(d.groups_at(2), vec!["user:1"]);
        assert_eq!(d.counts(), [0, 0, 1]);
        d.fence("user:1", 1, 10, 12);
        d.fence("user:1", 1, 20, 20); // nothing to void: not recorded
        assert_eq!(d.group("user:1").fences.len(), 1);
        assert!(!d.is_fenced("user:1:x", 1, 10));
        assert!(d.is_fenced("user:1:x", 1, 11));
        assert!(d.is_fenced("user:1:x", 1, 12));
        assert!(
            !d.is_fenced("user:1:x", 1, 13),
            "written after it got the group back"
        );
        assert!(!d.is_fenced("user:1:x", 2, 11));
        assert!(!d.is_fenced("user:9:x", 1, 11));
    }
}
