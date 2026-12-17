//! Helpers shared by the integration tests. Use them from any test file
//! (`use crate::support::SplitMix64;`); adding a test should never require
//! editing this file.
//!
//! Author: Animesh Kumar Dubey

/// A tiny deterministic pseudo-random generator (SplitMix64).
///
/// The tests need reproducible "random" data and the crate avoids
/// dependencies, so this 10-line generator replaces the `rand` crate. Not
/// suitable for anything security related.
pub struct SplitMix64(u64);

impl SplitMix64 {
    /// Creates a generator; the same seed always yields the same sequence.
    pub fn new(seed: u64) -> Self {
        Self(seed)
    }

    /// Next 64 random bits.
    pub fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// Uniform-ish integer in `low..=high` (modulo bias is fine for tests).
    pub fn range(&mut self, low: i64, high: i64) -> i64 {
        let span = (high - low + 1) as u64;
        low + (self.next_u64() % span) as i64
    }

    /// Uniform-ish index in `0..len`.
    pub fn index(&mut self, len: usize) -> usize {
        (self.next_u64() % len as u64) as usize
    }

    /// A vector of `len` values in `low..=high`.
    pub fn vec(&mut self, len: usize, low: i64, high: i64) -> Vec<i64> {
        (0..len).map(|_| self.range(low, high)).collect()
    }
}
