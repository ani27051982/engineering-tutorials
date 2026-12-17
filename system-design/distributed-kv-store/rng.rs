//! Seeded randomness for the load simulation and the tests.
//!
//! [`SplitMix64`] (Steele, Lea and Flood, 2014) is a 64-bit counter run
//! through a strong mixing function: one `u64` of state, every seed valid,
//! the same sequence on every machine. It is not cryptographically secure,
//! which does not matter for a workload generator.
//!
//! [`Zipf`] draws key ranks with probability proportional to `1 / rank`,
//! the classic skew of real key-value traffic (a few hot keys, a long
//! tail). The weights are integers, so the draws do not depend on the
//! platform's floating-point library.
//!
//! Author: Animesh Kumar Dubey

/// SplitMix64.
#[derive(Debug, Clone)]
pub struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    /// A generator that always produces the same sequence for `seed`.
    pub fn new(seed: u64) -> Self {
        SplitMix64 { state: seed }
    }

    /// The next 64 random bits.
    pub fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// A number in `0..n` (`n > 0`).
    pub fn below(&mut self, n: u64) -> u64 {
        self.next_u64() % n
    }

    /// True with probability `pct` percent.
    pub fn percent(&mut self, pct: u64) -> bool {
        self.below(100) < pct
    }
}

/// Zipf-distributed ranks `0..n` (rank 0 is the hottest).
#[derive(Debug, Clone)]
pub struct Zipf {
    cumulative: Vec<u64>,
}

impl Zipf {
    /// Ranks `0..n` with weights `1 / (rank + 1)`.
    pub fn new(n: usize) -> Self {
        let mut total = 0u64;
        let cumulative = (1..=n.max(1) as u64)
            .map(|r| {
                total += 1_000_000_000_000 / r;
                total
            })
            .collect();
        Zipf { cumulative }
    }

    /// Draw a rank.
    pub fn sample(&self, rng: &mut SplitMix64) -> usize {
        let total = *self.cumulative.last().expect("n >= 1");
        let x = rng.below(total);
        self.cumulative.partition_point(|&c| c <= x)
    }

    /// The share of draws, in percent, that rank 0 gets.
    pub fn top_share_pct(&self) -> f64 {
        self.cumulative[0] as f64 * 100.0 / *self.cumulative.last().expect("n >= 1") as f64
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_first_output_for_seed_zero() {
        assert_eq!(SplitMix64::new(0).next_u64(), 0xE220_A839_7B1D_CDAF);
    }

    #[test]
    fn zipf_is_skewed_and_in_range() {
        let z = Zipf::new(1_000);
        let mut r = SplitMix64::new(1);
        let mut counts = vec![0u64; 1_000];
        for _ in 0..100_000 {
            counts[z.sample(&mut r)] += 1;
        }
        // Rank 0 gets 1/H(1000) of the draws, about 13.4%.
        assert!((12_500..14_500).contains(&counts[0]), "{}", counts[0]);
        assert!(counts[0] > 5 * counts[9]);
        assert!((z.top_share_pct() - 13.36).abs() < 0.05);
    }
}
