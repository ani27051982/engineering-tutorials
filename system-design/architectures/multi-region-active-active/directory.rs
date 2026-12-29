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
//! writes for the group), wait until the new home has applied everything
//! the old home had applied, then flip the home and bump the epoch. The
//! wait covers every region's writes, not only the old home's own: after
//! two moves in a row the group's data still contains writes made in the
//! home before the last one. A naive flip without the wait loses the
//! writes still in flight.
//!
//! **Fences.** When a home region dies before it shipped some acknowledged
//! writes and its groups are failed over, those writes must never come back
//! (other regions have moved on without them). A fence records "writes of
//! region `r` with sequence numbers in `(s, t]` are void for this group",
//! where `s` is what the new home had applied from `r` and `t` the last
//! write `r` made before it died; every region discards them on arrival.
//! They are the data the RPO counts. Writes `r` makes after it is given a
//! group back are above `t` and stay valid. (The lesson reads `t` from the
//! dead region's log. A real control plane cannot, so it stamps every write
//! with the epoch it was made in and voids what the old epoch still sends.)
//!
//! **Default homes.** Most groups never get an entry of their own: they live
//! at the home their hash gives. A failover has to move those too, so the
//! directory also keeps one placement per default home, and a group without
//! an entry follows it. Usernames do not: their claims have their own rules
//! ([`crate::geo::UniqueMode`]) and never fail over.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::hash_str;
use crate::session::VersionVector;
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

/// Is `group` the name of a group that can be placed: `user:{id}` or one of
/// `shard:0` to `shard:63`? (A username's owner is not tied to a home.)
pub fn is_group(group: &str) -> bool {
    if let Some(id) = group.strip_prefix("user:") {
        return !id.is_empty() && !id.contains(':');
    }
    match group.strip_prefix("shard:") {
        // Written exactly as `group_of` writes it: `shard:07` is no group.
        Some(n) => n
            .parse::<u64>()
            .is_ok_and(|i| i < SHARDS && i.to_string() == n),
        None => false,
    }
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
    /// Everything the old home had applied when it was fenced, from every
    /// region: the new home must have applied all of it.
    pub fence: VersionVector,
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

impl Group {
    fn at(home: usize) -> Self {
        Group {
            home,
            epoch: 0,
            moving: None,
            fences: Vec::new(),
        }
    }

    fn voids(&self, origin: usize, seq: u64) -> bool {
        self.fences
            .iter()
            .any(|&(r, s, t)| r == origin && seq > s && seq <= t)
    }
}

/// The placement of every group that has one, and of the groups that never
/// got one, by their default home.
#[derive(Debug, Clone)]
pub struct Directory {
    groups: BTreeMap<String, Group>,
    defaults: [Group; N],
    any_fence: bool,
}

impl Default for Directory {
    fn default() -> Self {
        Directory {
            groups: BTreeMap::new(),
            defaults: std::array::from_fn(Group::at),
            any_fence: false,
        }
    }
}

impl Directory {
    /// An empty directory (every group at its default home).
    pub fn new() -> Self {
        Directory::default()
    }

    /// The group's placement.
    pub fn group(&self, group: &str) -> Group {
        if let Some(g) = self.groups.get(group) {
            return g.clone();
        }
        let home = default_home(group);
        if group.starts_with("uname:") {
            return Group::at(home);
        }
        self.defaults[home].clone()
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
            self.any_fence = true;
        }
    }

    /// Give a move up: the old home keeps the group and accepts writes
    /// again. Returns true if a move was running.
    pub fn cancel_move(&mut self, group: &str) -> bool {
        self.groups
            .get_mut(group)
            .is_some_and(|g| g.moving.take().is_some())
    }

    /// Fail over every group without an entry that lives in `region`: void
    /// its writes numbered `last_valid_seq + 1 ..= last_void_seq` and make
    /// `to` their home.
    pub fn fail_over_defaults(
        &mut self,
        region: usize,
        to: usize,
        last_valid_seq: u64,
        last_void_seq: u64,
    ) {
        for d in self.defaults.iter_mut().filter(|d| d.home == region) {
            d.home = to;
            d.epoch += 1;
            if last_void_seq > last_valid_seq {
                d.fences.push((region, last_valid_seq, last_void_seq));
                self.any_fence = true;
            }
        }
    }

    /// Does `region` own the writes of `key` (never for a username)?
    pub fn owns(&self, region: usize, key: &str) -> bool {
        !key.starts_with("uname:") && self.home_of(key) == region
    }

    /// Is a write by `origin` with sequence number `seq` to `key` void?
    pub fn is_fenced(&self, key: &str, origin: usize, seq: u64) -> bool {
        if !self.any_fence || key.starts_with("uname:") {
            return false;
        }
        let group = group_of(key);
        self.groups
            .get(&group)
            .unwrap_or_else(|| &self.defaults[default_home(&group)])
            .voids(origin, seq)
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
                fence: VersionVector([0, 10, 0]),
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

    #[test]
    fn a_move_can_be_cancelled() {
        let mut d = Directory::new();
        d.assign("user:1", 1);
        assert!(!d.cancel_move("user:1") && !d.cancel_move("user:2"));
        d.begin_move(
            "user:1",
            Move {
                to: 2,
                fence: VersionVector::new(),
                started_us: 0,
            },
        );
        assert!(d.cancel_move("user:1"));
        assert_eq!((d.group("user:1").home, d.group("user:1").epoch), (1, 0));
        assert!(d.moving().is_empty());
    }

    #[test]
    fn groups_without_an_entry_follow_their_default_home() {
        let mut d = Directory::new();
        let at = |h: usize| {
            (0..)
                .map(|i| format!("user:{i}"))
                .find(|g| default_home(g) == h)
                .unwrap()
        };
        let (lost, other) = (at(2), at(0));
        d.fail_over_defaults(2, 1, 5, 7);
        assert_eq!((d.group(&lost).home, d.group(&lost).epoch), (1, 1));
        assert_eq!((d.group(&other).home, d.group(&other).epoch), (0, 0));
        let key = format!("{lost}:bio");
        assert!(d.owns(1, &key) && !d.owns(2, &key));
        assert!(!d.is_fenced(&key, 2, 5));
        assert!(d.is_fenced(&key, 2, 6) && d.is_fenced(&key, 2, 7));
        assert!(!d.is_fenced(&key, 2, 8));
        // An entry made later keeps the fence.
        d.flip(&lost, 2);
        assert!(d.is_fenced(&key, 2, 6));
        // A username never fails over and is never void.
        let name = (0..)
            .map(|i| format!("uname:n{i}"))
            .find(|g| default_home(g) == 2)
            .unwrap();
        assert_eq!(d.group(&name).home, 2);
        assert!(!d.is_fenced(&name, 2, 6) && !d.owns(2, &name));
    }

    #[test]
    fn group_names_that_can_be_placed() {
        for g in ["user:42", "user:a.b", "shard:0", "shard:63"] {
            assert!(is_group(g), "{g}");
        }
        for g in [
            "user:",
            "user:42:cart",
            "shard:64",
            "shard:07",
            "shard:-1",
            "shard:",
            "uname:neo",
            "x",
        ] {
            assert!(!is_group(g), "{g}");
        }
    }
}
