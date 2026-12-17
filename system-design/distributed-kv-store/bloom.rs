//! A Bloom filter: "definitely not here" or "maybe here" in a few bits per
//! key.
//!
//! Every SSTable carries one over its keys. A read checks the filter before
//! touching the table's data: a "no" costs no disk read at all, and that is
//! what keeps point reads cheap when a key could be in any of many tables.
//! A "maybe" can be wrong (a *false positive*), never a "no".
//!
//! With `m` bits for `n` keys and `k` hash functions the false-positive
//! rate is about `(1 - e^(-kn/m))^k`; the best `k` is `(m/n) ln 2`. Ten bits
//! per key and 7 hashes give about 0.8%. The `k` hashes come from two by
//! double hashing (Kirsch and Mitzenmacher): `h1 + i * h2`.
//!
//! Author: Animesh Kumar Dubey

use crate::hash::{hash_str, mix};

/// A fixed-size Bloom filter.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Bloom {
    bits: Vec<u64>,
    m: u64,
    k: u32,
}

impl Bloom {
    /// A filter sized for `keys` keys at `bits_per_key` bits each (0: no
    /// filter, every answer is "maybe").
    pub fn new(keys: usize, bits_per_key: usize) -> Self {
        let m = (keys.max(1) * bits_per_key.max(1)).max(64) as u64;
        // k = round(bits_per_key * ln 2), in integers: ln 2 ~ 0.69. Zero
        // bits per key means no filter: every lookup is a "maybe".
        let k = if bits_per_key == 0 {
            0
        } else {
            ((bits_per_key * 69 + 50) / 100).clamp(1, 30) as u32
        };
        Bloom {
            bits: vec![0; m.div_ceil(64) as usize],
            m,
            k,
        }
    }

    fn positions(&self, key: &str) -> impl Iterator<Item = u64> + '_ {
        let h1 = hash_str(key);
        let h2 = mix(h1) | 1;
        (0..self.k as u64).map(move |i| h1.wrapping_add(i.wrapping_mul(h2)) % self.m)
    }

    /// Add a key.
    pub fn insert(&mut self, key: &str) {
        let pos: Vec<u64> = self.positions(key).collect();
        for p in pos {
            self.bits[(p / 64) as usize] |= 1 << (p % 64);
        }
    }

    /// `false`: the key was never inserted. `true`: it may have been.
    pub fn may_contain(&self, key: &str) -> bool {
        self.positions(key)
            .all(|p| self.bits[(p / 64) as usize] & (1 << (p % 64)) != 0)
    }

    /// Size in bytes (what the filter costs on disk and in memory).
    pub fn size_bytes(&self) -> usize {
        self.bits.len() * 8
    }

    /// Number of hash functions.
    pub fn hashes(&self) -> u32 {
        self.k
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_false_negatives_and_about_one_percent_false_positives() {
        let mut b = Bloom::new(1_000, 10);
        for i in 0..1_000 {
            b.insert(&format!("in-{i}"));
        }
        assert_eq!(b.hashes(), 7);
        assert!((0..1_000).all(|i| b.may_contain(&format!("in-{i}"))));
        let fp = (0..10_000)
            .filter(|i| b.may_contain(&format!("out-{i}")))
            .count();
        assert!(
            fp < 250,
            "{fp} false positives in 10,000 (expected about 80)"
        );
        let tiny = Bloom::new(1_000, 2);
        assert!(tiny.size_bytes() < b.size_bytes());
        let none = Bloom::new(1_000, 0);
        assert!(none.may_contain("anything") && none.hashes() == 0);
    }
}
