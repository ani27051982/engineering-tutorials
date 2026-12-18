//! Session tokens: read-your-writes and monotonic reads across regions.
//!
//! Each region numbers its own writes 1, 2, 3, ... (its replication log)
//! and applies every other region's writes in that order, so one vector
//! says exactly what a region has: `applied[o]` = every write of region `o`
//! up to that number. The client keeps a [`VersionVector`] of the highest
//! write number per region it has made or read (it travels as the
//! `X-Session-Token` header, for example `ap-south:0,eu-west:42,us-east:7`).
//! A region may answer a read only when its applied vector dominates the
//! token; otherwise it waits a little for replication, then forwards the
//! read to a region that has the write, and never answers older data.
//!
//! The token is small (one number per region), says nothing about other
//! users, and needs no coordination: it is the usual way to give a user
//! "I see what I just did" on top of an eventually consistent store.
//!
//! Author: Animesh Kumar Dubey

use crate::store::{region_index, N, REGION_NAMES};
use std::fmt;

/// One write number per region.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Hash)]
pub struct VersionVector(pub [u64; N]);

impl VersionVector {
    /// The zero vector (a new session).
    pub fn new() -> Self {
        VersionVector([0; N])
    }

    /// True when every entry of `self` is at least the same entry of `o`.
    pub fn dominates(&self, o: &VersionVector) -> bool {
        (0..N).all(|i| self.0[i] >= o.0[i])
    }

    /// Raise entry `region` to at least `seq`.
    pub fn observe(&mut self, region: usize, seq: u64) {
        self.0[region] = self.0[region].max(seq);
    }

    /// Entry-wise maximum.
    pub fn merge(&mut self, o: &VersionVector) {
        for i in 0..N {
            self.0[i] = self.0[i].max(o.0[i]);
        }
    }

    /// The regions whose entry in `self` is below `need`: where the
    /// missing writes come from.
    pub fn missing_from(&self, need: &VersionVector) -> Vec<usize> {
        (0..N).filter(|&i| self.0[i] < need.0[i]).collect()
    }

    /// Parse `ap-south:3,eu-west:0,us-east:7` (missing regions are 0).
    pub fn parse(s: &str) -> Result<Self, String> {
        let mut v = VersionVector::new();
        for part in s.split(',').map(str::trim).filter(|p| !p.is_empty()) {
            let (r, n) = part
                .split_once(':')
                .ok_or_else(|| format!("bad token entry {part:?}"))?;
            let i = region_index(r).ok_or_else(|| format!("unknown region {r:?}"))?;
            v.0[i] = n.parse().map_err(|_| format!("bad number in {part:?}"))?;
        }
        Ok(v)
    }
}

impl fmt::Display for VersionVector {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for i in 0..N {
            if i > 0 {
                f.write_str(",")?;
            }
            write!(f, "{}:{}", REGION_NAMES[i], self.0[i])?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dominance_merge_and_missing() {
        let a = VersionVector([3, 1, 0]);
        let b = VersionVector([2, 1, 4]);
        assert!(!a.dominates(&b) && !b.dominates(&a));
        let mut c = a;
        c.merge(&b);
        assert_eq!(c, VersionVector([3, 1, 4]));
        assert!(c.dominates(&a) && c.dominates(&b));
        assert_eq!(a.missing_from(&b), vec![2]);
        let mut d = VersionVector::new();
        d.observe(1, 5);
        d.observe(1, 2);
        assert_eq!(d, VersionVector([0, 5, 0]));
    }

    #[test]
    fn token_round_trip_and_errors() {
        let v = VersionVector([3, 0, 7]);
        let s = v.to_string();
        assert_eq!(s, "ap-south:3,eu-west:0,us-east:7");
        assert_eq!(VersionVector::parse(&s), Ok(v));
        assert_eq!(
            VersionVector::parse("us-east:2"),
            Ok(VersionVector([0, 0, 2]))
        );
        assert_eq!(VersionVector::parse(""), Ok(VersionVector::new()));
        assert!(VersionVector::parse("mars:1").is_err());
        assert!(VersionVector::parse("eu-west").is_err());
        assert!(VersionVector::parse("eu-west:x").is_err());
    }
}
