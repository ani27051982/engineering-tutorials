//! TinyLFU's frequency sketch: a count-min sketch of 4-bit counters with
//! periodic aging.
//!
//! An admission filter has to answer "how often was this key read
//! recently?" for keys that are *not* in the cache, without keeping a map
//! entry per key ever seen. A count-min sketch does it in a few bytes per
//! cached entry: `DEPTH` rows of counters, each key hashed to one counter
//! per row; the estimate is the minimum of its counters (collisions can
//! only add, so the minimum is the closest to the truth).
//!
//! Three details from the TinyLFU paper (Einziger, Friedman and Manes,
//! 2017) and Caffeine:
//!
//! * **4-bit counters.** Admission only compares frequencies, and a
//!   counter that saturates at 15 is plenty for that; two counters per
//!   byte.
//! * **Conservative update.** Only the counters equal to the current
//!   minimum are incremented, which cuts the over-estimate from collisions.
//! * **Aging ("reset").** After `sample_size` increments (10 x the cache
//!   capacity) every counter is halved, and so is the count of increments:
//!   the next halvings come every 5 x the capacity. Without it a key that was hot
//!   yesterday would keep a full counter forever and block today's hot keys
//!   (`regression_tinylfu_sketch_never_ages`).
//!
//! Author: Animesh Kumar Dubey

use crate::rng::mix;

/// Rows of the sketch.
pub const DEPTH: usize = 4;
const SEEDS: [u64; DEPTH] = [
    0x9E37_79B9_7F4A_7C15,
    0xC2B2_AE3D_27D4_EB4F,
    0x1656_67B1_9E37_79F9,
    0x27D4_EB2F_1656_67C5,
];

/// A count-min sketch of 4-bit counters with aging.
#[derive(Debug, Clone)]
pub struct FrequencySketch {
    width: usize,       // counters per row, a power of two
    rows: Vec<Vec<u8>>, // two counters per byte
    additions: u64,
    sample_size: u64,
    resets: u64,
    aging: bool,
}

impl FrequencySketch {
    /// A sketch for a cache of `capacity` entries: `next_pow2(4 x capacity)`
    /// counters per row (at least 64), so 8 bytes per cached entry for the
    /// four rows, first aged after `10 x capacity` increments, then every
    /// `5 x capacity`. (Caffeine also keeps 16 counters per entry.)
    pub fn new(capacity: usize) -> Self {
        let width = (4 * capacity).max(64).next_power_of_two();
        FrequencySketch {
            width,
            rows: vec![vec![0; width / 2]; DEPTH],
            additions: 0,
            sample_size: 10 * capacity.max(1) as u64,
            resets: 0,
            aging: true,
        }
    }

    /// Turn aging off (only to show what goes wrong without it).
    pub fn without_aging(mut self) -> Self {
        self.aging = false;
        self
    }

    fn index(&self, key: u64, row: usize) -> usize {
        (mix(key ^ SEEDS[row]) as usize) & (self.width - 1)
    }

    fn get(&self, row: usize, i: usize) -> u8 {
        (self.rows[row][i >> 1] >> ((i & 1) * 4)) & 0x0F
    }

    fn set(&mut self, row: usize, i: usize, v: u8) {
        let shift = (i & 1) * 4;
        let b = &mut self.rows[row][i >> 1];
        *b = (*b & !(0x0F << shift)) | (v << shift);
    }

    /// The estimated recent frequency of `key` (0 to 15).
    pub fn frequency(&self, key: u64) -> u8 {
        (0..DEPTH)
            .map(|r| self.get(r, self.index(key, r)))
            .min()
            .unwrap_or(0)
    }

    /// Record one read of `key`.
    pub fn increment(&mut self, key: u64) {
        let idx: [usize; DEPTH] = std::array::from_fn(|r| self.index(key, r));
        let min = (0..DEPTH).map(|r| self.get(r, idx[r])).min().unwrap_or(0);
        if min == 15 {
            return;
        }
        for (r, &i) in idx.iter().enumerate() {
            if self.get(r, i) == min {
                self.set(r, i, min + 1);
            }
        }
        self.additions += 1;
        if self.aging && self.additions >= self.sample_size {
            self.reset();
        }
    }

    /// Halve every counter (the periodic aging step).
    pub fn reset(&mut self) {
        for row in &mut self.rows {
            for b in row.iter_mut() {
                // Halve both nibbles at once: shift right and drop the bit
                // that crossed from the high nibble into the low one.
                *b = (*b >> 1) & 0x77;
            }
        }
        self.additions /= 2;
        self.resets += 1;
    }

    /// How many times the sketch has been aged.
    pub fn resets(&self) -> u64 {
        self.resets
    }

    /// Memory used by the counters, in bytes.
    pub fn bytes(&self) -> usize {
        DEPTH * self.width / 2
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counts_estimate_and_saturate() {
        let mut s = FrequencySketch::new(1000);
        for _ in 0..5 {
            s.increment(42);
        }
        s.increment(7);
        assert_eq!(s.frequency(42), 5);
        assert_eq!(s.frequency(7), 1);
        assert_eq!(s.frequency(99_999), 0);
        for _ in 0..40 {
            s.increment(42);
        }
        assert_eq!(s.frequency(42), 15, "4-bit counters saturate at 15");
        assert_eq!(s.bytes(), 4 * 4096 / 2);
    }

    #[test]
    fn aging_halves_every_counter() {
        let mut s = FrequencySketch::new(64); // sample size 640
        for _ in 0..12 {
            s.increment(1);
        }
        for k in 1000..1630 {
            s.increment(k);
        }
        assert_eq!(s.resets(), 1);
        assert_eq!(s.frequency(1), 6, "12 halved");
        let mut n = FrequencySketch::new(64).without_aging();
        for _ in 0..12 {
            n.increment(1);
        }
        for k in 1000..3000 {
            n.increment(k);
        }
        assert_eq!(n.resets(), 0);
        assert!(n.frequency(1) >= 12);
    }

    #[test]
    fn the_minimum_rarely_overestimates_much() {
        let mut s = FrequencySketch::new(4096);
        for k in 0..4096u64 {
            s.increment(k);
        }
        let over = (0..4096u64).filter(|&k| s.frequency(k) > 1).count();
        assert!(over < 200, "{over} of 4096 keys over-estimated");
    }
}
