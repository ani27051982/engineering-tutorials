//! Seeded randomness, integer hashing and a Zipf sampler, all exactly
//! reproducible.
//!
//! `ln` and `exp` from the platform's maths library may differ in the last
//! bit between machines, and golden files must not. So [`ln`] and [`exp`]
//! here use only operations that IEEE 754 specifies exactly. The approach is
//! the one of the [multi-level cache](../multi-level-cache/) lesson, reduced
//! to what this lesson needs.
//!
//! SplitMix64 is not cryptographically secure: use it for simulations and
//! sampling, never for secrets.
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};

/// SplitMix64: a 64-bit counter run through a mixing function.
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
        mix(self.state)
    }

    /// A uniform number in `[0, 1)`.
    pub fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 / (1u64 << 53) as f64
    }

    /// True with probability `p`.
    pub fn chance(&mut self, p: f64) -> bool {
        self.next_f64() < p
    }
}

/// The SplitMix64 finaliser, also used as a hash of integers.
pub fn mix(mut z: u64) -> u64 {
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
}

/// A uniform number in `[0, 1)` that depends only on `key` and `salt`, for
/// properties an item keeps for life (its size, its rebuild cost).
pub fn unit(key: u64, salt: u64) -> f64 {
    SplitMix64::new(mix(key) ^ salt).next_f64()
}

/// A hasher for the `u64` keys this lesson generates itself: much faster
/// than the default. No code iterates such a map, so its order cannot leak
/// into a result.
#[derive(Debug, Default, Clone, Copy)]
pub struct IdHasher(u64);

impl Hasher for IdHasher {
    fn finish(&self) -> u64 {
        self.0
    }
    fn write(&mut self, bytes: &[u8]) {
        for b in bytes {
            self.0 = mix(self.0 ^ u64::from(*b));
        }
    }
    fn write_u64(&mut self, n: u64) {
        self.0 = mix(self.0 ^ n);
    }
}

/// A `HashMap` keyed by integers.
pub type IdMap<K, V> = HashMap<K, V, BuildHasherDefault<IdHasher>>;

/// Natural logarithm of a normal `x > 0`, from exactly specified operations:
/// `x = m * 2^e`, then `ln m = 2 atanh((m - 1) / (m + 1))` as a series.
pub fn ln(x: f64) -> f64 {
    assert!(x.is_normal() && x > 0.0, "ln of {x}");
    let bits = x.to_bits();
    let mut e = ((bits >> 52) & 0x7FF) as i64 - 1023;
    let mut m = f64::from_bits((bits & 0x000F_FFFF_FFFF_FFFF) | (1023u64 << 52));
    if m > std::f64::consts::SQRT_2 {
        m /= 2.0;
        e += 1;
    }
    let t = (m - 1.0) / (m + 1.0);
    let t2 = t * t;
    let (mut power, mut sum) = (t, 0.0);
    for k in 0..16 {
        sum += power / f64::from(2 * k + 1);
        power *= t2;
    }
    2.0 * sum + e as f64 * std::f64::consts::LN_2
}

/// `e^x` for `|x| <= 700`: `x = k ln 2 + r`, a Taylor series for `e^r`, and
/// `2^k` built from its bits.
pub fn exp(x: f64) -> f64 {
    assert!(x.abs() <= 700.0, "exp of {x}");
    let k = (x / std::f64::consts::LN_2).round();
    let r = x - k * std::f64::consts::LN_2;
    let (mut term, mut sum) = (1.0, 1.0);
    for n in 1..24 {
        term = term * r / f64::from(n);
        sum += term;
    }
    sum * f64::from_bits(((k as i64 + 1023) as u64) << 52)
}

/// A Zipf distribution over ranks `1..=n`: `P(rank = k)` proportional to
/// `k^-s`. A few keys get most of the reads and a long tail gets the rest.
#[derive(Debug, Clone)]
pub struct Zipf {
    cdf: Vec<f64>,
}

impl Zipf {
    /// The distribution over `1..=n` with exponent `s`.
    pub fn new(n: u64, s: f64) -> Self {
        assert!(n > 0, "a Zipf distribution needs at least one rank");
        let mut total = 0.0;
        let mut cdf: Vec<f64> = (1..=n)
            .map(|k| {
                total += exp(-s * ln(k as f64));
                total
            })
            .collect();
        for c in &mut cdf {
            *c /= total;
        }
        Zipf { cdf }
    }

    /// One rank, `1..=n`.
    pub fn sample(&self, rng: &mut SplitMix64) -> u64 {
        let u = rng.next_f64();
        let i = self.cdf.partition_point(|&c| c <= u);
        i.min(self.cdf.len() - 1) as u64 + 1
    }
}

/// Round to `places` decimals for reports.
pub fn round_to(x: f64, places: i32) -> f64 {
    let f = 10f64.powi(places);
    (x * f).round() / f
}

/// `100 a / b`, rounded to two decimals (0 when `b` is 0).
pub fn pct(a: u64, b: u64) -> f64 {
    round_to(100.0 * a as f64 / b.max(1) as f64, 2)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splitmix_matches_the_reference_output() {
        assert_eq!(SplitMix64::new(0).next_u64(), 0xE220_A839_7B1D_CDAF);
        let mut r = SplitMix64::new(7);
        let hits = (0..10_000).filter(|_| r.chance(0.25)).count();
        assert!((2_300..2_700).contains(&hits), "{hits}");
        assert_eq!(unit(5, 1), unit(5, 1));
        assert_ne!(unit(5, 1), unit(5, 2));
    }

    #[test]
    fn ln_and_exp_match_the_platform() {
        for x in [1e-300f64, 0.001, 0.5, 1.0, 1.4, 1.5, 2.0, 12_345.678, 1e300] {
            let tol = 4.0 * f64::EPSILON * x.ln().abs().max(1.0);
            assert!((ln(x) - x.ln()).abs() <= tol, "ln({x})");
        }
        for x in [-20.5f64, -1.0, 0.0, 0.5, 1.0, 14.0] {
            let tol = 1e-13 * f64::exp(x);
            assert!((exp(x) - f64::exp(x)).abs() <= tol, "exp({x})");
        }
    }

    #[test]
    fn zipf_ranks_follow_the_exponent() {
        let z = Zipf::new(1_000, 1.0);
        let mut r = SplitMix64::new(9);
        let mut counts = vec![0u32; 1_001];
        for _ in 0..200_000 {
            counts[z.sample(&mut r) as usize] += 1;
        }
        let ratio = f64::from(counts[1]) / f64::from(counts[2]);
        assert!((ratio - 2.0).abs() < 0.1, "P(1) / P(2) = {ratio}");
        assert_eq!(counts[0], 0);
    }

    #[test]
    fn id_map_works_with_any_integer_key() {
        let mut m: IdMap<u64, u32> = IdMap::default();
        let mut b: IdMap<u8, u32> = IdMap::default();
        for i in 0..200u8 {
            m.insert(u64::from(i) * 7, u32::from(i));
            b.insert(i, u32::from(i));
        }
        assert_eq!((m.get(&700), b.get(&100)), (Some(&100), Some(&100)));
        assert_eq!((m.len(), b.len()), (200, 200));
    }

    #[test]
    fn reports_round_and_survive_an_empty_total() {
        assert_eq!(round_to(1.23456, 2), 1.23);
        assert_eq!((pct(1, 3), pct(0, 0)), (33.33, 0.0));
    }
}
