//! Injected randomness and a few deterministic number helpers.
//!
//! The simulation and the worked examples all draw from a seeded
//! [`SplitMix64`], and keys are placed with [`hash_str`], so every number in
//! the golden files is reproducible.
//!
//! Floating point: `+ - * /` and `sqrt` are exactly specified by IEEE 754,
//! but `ln`, `exp` and `cos` come from the platform's maths library and may
//! differ in the last bit between machines. A golden file must not depend on
//! that, so [`ln`] here is built from the exact operations only (an `atanh`
//! series), and the samplers use it.
//!
//! **Security note.** SplitMix64 is fast and statistically good but it is
//! not cryptographically secure. That is fine for simulation and for
//! spreading keys over partitions (a real store would use a keyed hash such
//! as SipHash if clients can choose keys to attack one partition); never
//! use it for secrets.
//!
//! (Copied from the partitioning-rebalancing lesson, itself copied from the
//! bulkhead lesson.)
//!
//! Author: Animesh Kumar Dubey

/// SplitMix64 (Steele, Lea and Flood, 2014): a 64-bit counter run through a
/// strong mixing function. One `u64` of state, every seed is valid.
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

    /// A uniform number in `[0, 1)` with 53 random bits.
    pub fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 / (1u64 << 53) as f64
    }

    /// A uniform integer in `0..n` (`n > 0`), by Lemire's multiply-shift
    /// (the tiny bias is irrelevant here and the result is deterministic).
    pub fn below(&mut self, n: u64) -> u64 {
        assert!(n > 0, "below(0)");
        ((self.next_u64() as u128 * n as u128) >> 64) as u64
    }

    /// True with probability `p`.
    pub fn chance(&mut self, p: f64) -> bool {
        self.next_f64() < p
    }

    /// An exponentially distributed number with the given mean
    /// (inter-arrival times of a Poisson process).
    pub fn exp(&mut self, mean: f64) -> f64 {
        // 1 - u is in (0, 1], so ln never sees 0.
        -mean * ln(1.0 - self.next_f64())
    }
}

/// The SplitMix64 finaliser: a good 64-bit mixing function, also used as a
/// hash of integers.
pub fn mix(mut z: u64) -> u64 {
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
}

/// FNV-1a over the bytes of `s`, then [`mix`]: a stable hash of a key that does not change between Rust versions (unlike `DefaultHasher`).
pub fn hash_str(s: &str) -> u64 {
    let mut h: u64 = 0xCBF2_9CE4_8422_2325;
    for b in s.bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(0x0000_0100_0000_01B3);
    }
    mix(h)
}

/// Natural logarithm of `x > 0` using only exactly specified IEEE 754
/// operations, so the result is the same on every machine.
///
/// `x = m * 2^e` with `m` in `[sqrt(1/2), sqrt(2))`, then
/// `ln(m) = 2 * atanh(t)` with `t = (m - 1) / (m + 1)`, `|t| < 0.172`, and
/// the series `t + t^3/3 + t^5/5 + ...` converges to full precision in
/// about a dozen terms.
pub fn ln(x: f64) -> f64 {
    assert!(x > 0.0 && x.is_finite(), "ln of {x}");
    const LN2: f64 = std::f64::consts::LN_2;
    const SQRT2: f64 = std::f64::consts::SQRT_2;
    let mut bits = x.to_bits();
    let mut e: i64 = ((bits >> 52) & 0x7FF) as i64;
    if e == 0 {
        // Subnormal: scale up by 2^54 first.
        bits = (x * (1u64 << 54) as f64).to_bits();
        e = ((bits >> 52) & 0x7FF) as i64 - 54;
    }
    e -= 1023;
    // Mantissa in [1, 2).
    let mut m = f64::from_bits((bits & 0x000F_FFFF_FFFF_FFFF) | 0x3FF0_0000_0000_0000);
    if m >= SQRT2 {
        m /= 2.0;
        e += 1;
    }
    let t = (m - 1.0) / (m + 1.0);
    let t2 = t * t;
    let mut term = t;
    let mut sum = 0.0;
    let mut k = 1.0;
    while k < 60.0 {
        let add = term / k;
        if add == 0.0 {
            break;
        }
        sum += add;
        term *= t2;
        k += 2.0;
    }
    2.0 * sum + e as f64 * LN2
}

/// Round to `places` decimals for reports (deterministic: exact operations).
pub fn round_to(x: f64, places: i32) -> f64 {
    let f = 10f64.powi(places);
    (x * f).round() / f
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splitmix_is_reproducible_and_known() {
        let mut a = SplitMix64::new(1);
        let mut b = SplitMix64::new(1);
        let xs: Vec<u64> = (0..4).map(|_| a.next_u64()).collect();
        let ys: Vec<u64> = (0..4).map(|_| b.next_u64()).collect();
        assert_eq!(xs, ys);
        // First output for seed 0, from the reference implementation.
        assert_eq!(SplitMix64::new(0).next_u64(), 0xE220_A839_7B1D_CDAF);
    }

    #[test]
    fn uniform_helpers_stay_in_range() {
        let mut r = SplitMix64::new(7);
        for _ in 0..10_000 {
            let f = r.next_f64();
            assert!((0.0..1.0).contains(&f));
            assert!(r.below(6) < 6);
        }
        let hits = (0..10_000).filter(|_| r.chance(0.25)).count();
        assert!((2_300..2_700).contains(&hits), "{hits}");
    }

    #[test]
    fn ln_matches_the_platform_to_a_few_ulps() {
        for x in [
            1e-300, 1e-12, 0.001, 0.5, 0.7, 1.0, 1.5, 2.0, 10.0, 12345.678, 1e300,
        ] {
            let (ours, std) = (ln(x), x.ln());
            let tol = 4.0 * f64::EPSILON * std.abs().max(1.0);
            assert!((ours - std).abs() <= tol, "ln({x}) = {ours}, std {std}");
        }
        assert_eq!(ln(1.0), 0.0);
        // Subnormal input.
        assert!((ln(5e-324) - (5e-324f64).ln()).abs() < 1e-12);
    }

    #[test]
    fn exponential_samples_have_the_right_mean() {
        let mut r = SplitMix64::new(3);
        let n = 100_000;
        let mean: f64 = (0..n).map(|_| r.exp(20.0)).sum::<f64>() / n as f64;
        assert!((mean - 20.0).abs() < 0.3, "{mean}");
    }

    #[test]
    fn string_hash_is_stable() {
        assert_eq!(hash_str("tenant-1"), hash_str("tenant-1"));
        assert_ne!(hash_str("tenant-1"), hash_str("tenant-2"));
        assert_eq!(round_to(1.23456, 2), 1.23);
    }
}
