//! Injected randomness and a few deterministic number helpers.
//!
//! The workload (Zipf keys, think times), the simulated network (latency
//! jitter, dropped messages) and the retry jitter all draw from a seeded
//! [`SplitMix64`], so every number in the golden files is reproducible.
//! (Copied from the caching-layers/multi-level-cache lesson.)
//!
//! Floating point: `+ - * /` and `sqrt` are exactly specified by IEEE 754,
//! but `ln`, `exp` and `cos` come from the platform's maths library and may
//! differ in the last bit between machines. A golden file must not depend on
//! that, so [`ln`] and [`exp`] here are built from the exact operations only
//! (an `atanh` series and a Taylor series), and the samplers, including the
//! [`Zipf`] table, use them.
//!
//! **Security note.** SplitMix64 is fast and statistically good but it is
//! not cryptographically secure. That is fine for simulation, TTL jitter and
//! hashing keys onto a ring; never use it for secrets.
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

/// A `HashMap` hasher for `u64` keys that runs the key through [`mix`]: much
/// faster than the default SipHash and good enough for integer keys we
/// generate ourselves. (Never iterate a map built with it to make a decision:
/// the order is arbitrary; the code here only looks keys up.)
#[derive(Debug, Default, Clone, Copy)]
pub struct IdHasher(u64);

impl std::hash::Hasher for IdHasher {
    fn finish(&self) -> u64 {
        self.0
    }
    fn write(&mut self, bytes: &[u8]) {
        for b in bytes {
            self.0 = mix(self.0 ^ *b as u64);
        }
    }
    fn write_u64(&mut self, n: u64) {
        self.0 = mix(self.0 ^ n);
    }
    fn write_usize(&mut self, n: usize) {
        self.write_u64(n as u64);
    }
}

/// `BuildHasher` for [`IdHasher`].
pub type IdBuild = std::hash::BuildHasherDefault<IdHasher>;

/// A `HashMap` keyed by integers, hashed with [`IdHasher`].
pub type IdMap<K, V> = std::collections::HashMap<K, V, IdBuild>;

/// FNV-1a over the bytes of `s`, then [`mix`]: a stable hash of a tenant
/// name that does not change between Rust versions (unlike `DefaultHasher`).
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

/// `e^x` using only exactly specified IEEE 754 operations, so the result is
/// the same on every machine (unlike `f64::exp`).
///
/// `x = k ln 2 + r` with `|r| <= ln 2 / 2` (Cody-Waite reduction), `e^r` by its Taylor series
/// (about 20 terms reach full precision), and `2^k` built from its bits.
pub fn exp(x: f64) -> f64 {
    assert!(x.is_finite(), "exp of {x}");
    if x > 709.0 {
        return f64::INFINITY;
    }
    if x < -708.0 {
        return 0.0;
    }
    // Cody and Waite: ln 2 split in a high part with trailing zero bits
    // (so k x LN2_HI is exact) and the small rest.
    const LN2_HI: f64 = 6.931_471_803_691_238e-1;
    const LN2_LO: f64 = 1.908_214_929_270_587_7e-10;
    let k = (x / std::f64::consts::LN_2).round();
    let r = (x - k * LN2_HI) - k * LN2_LO;
    let mut term = 1.0;
    let mut sum = 1.0;
    let mut n = 1.0;
    while n < 40.0 {
        term = term * r / n;
        if term == 0.0 {
            break;
        }
        sum += term;
        n += 1.0;
    }
    // 2^k for k in the normal range [-1022, 1023].
    let k = k as i64;
    sum * f64::from_bits(((k + 1023) as u64) << 52)
}

/// `x^y` for `x > 0`, as `exp(y ln x)` (deterministic, see [`exp`]).
pub fn pow(x: f64, y: f64) -> f64 {
    exp(y * ln(x))
}

/// A Zipf distribution over ranks `1..=n`: `P(rank = k)` proportional to
/// `k^-s`. Real cache workloads (web objects, product pages, social
/// graphs) are close to Zipf with `s` between about 0.6 and 1.0: a few keys
/// get most of the reads and a long tail gets the rest.
///
/// The cumulative table is built once (8 bytes per rank) and sampled by
/// binary search, so a draw is one random number and `log2 n` comparisons.
#[derive(Debug, Clone)]
pub struct Zipf {
    s: f64,
    cdf: Vec<f64>,
}

impl Zipf {
    /// The distribution over `1..=n` with exponent `s`.
    pub fn new(n: usize, s: f64) -> Self {
        assert!(n > 0 && s >= 0.0, "zipf(n = {n}, s = {s})");
        let mut cdf = Vec::with_capacity(n);
        let mut total = 0.0;
        for k in 1..=n {
            total += pow(k as f64, -s);
            cdf.push(total);
        }
        for c in &mut cdf {
            *c /= total;
        }
        Zipf { s, cdf }
    }

    /// Number of ranks.
    pub fn n(&self) -> usize {
        self.cdf.len()
    }

    /// The exponent.
    pub fn s(&self) -> f64 {
        self.s
    }

    /// `P(rank = k)`.
    pub fn prob(&self, k: usize) -> f64 {
        assert!(k >= 1 && k <= self.n());
        self.cdf[k - 1] - if k > 1 { self.cdf[k - 2] } else { 0.0 }
    }

    /// `P(rank <= k)`: the share of reads that go to the `k` hottest keys.
    pub fn mass(&self, k: usize) -> f64 {
        if k == 0 {
            0.0
        } else {
            self.cdf[k.min(self.n()) - 1]
        }
    }

    /// One rank, `1..=n`.
    pub fn sample(&self, rng: &mut SplitMix64) -> u64 {
        let u = rng.next_f64();
        let i = self.cdf.partition_point(|&c| c <= u);
        (i.min(self.n() - 1) + 1) as u64
    }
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
    fn exp_and_pow_match_the_platform_to_a_few_ulps() {
        for x in [
            -700.0, -20.5, -1.0, -0.3, 0.0, 1e-9, 0.5, 1.0, 2.0, 10.0, 88.7, 700.0,
        ] {
            let (ours, std) = (exp(x), f64::exp(x));
            assert!(
                (ours - std).abs() <= 8.0 * f64::EPSILON * std,
                "exp({x}) = {ours}, std {std}"
            );
        }
        assert_eq!(exp(0.0), 1.0);
        let p = pow(1000.0, -0.9);
        assert!((p - 1000f64.powf(-0.9)).abs() < 1e-15, "{p}");
    }

    #[test]
    fn zipf_is_normalised_and_skewed() {
        let z = Zipf::new(1000, 1.0);
        assert!((z.mass(1000) - 1.0).abs() < 1e-12);
        // P(1) / P(2) = 2^s.
        assert!((z.prob(1) / z.prob(2) - 2.0).abs() < 1e-9);
        let mut r = SplitMix64::new(9);
        let n = 200_000;
        let ones = (0..n).filter(|_| z.sample(&mut r) == 1).count() as f64 / n as f64;
        assert!((ones - z.prob(1)).abs() < 0.005, "{ones} vs {}", z.prob(1));
        let mut r = SplitMix64::new(9);
        assert!((0..10_000).all(|_| (1..=1000).contains(&z.sample(&mut r))));
        // s = 0 is uniform.
        let u = Zipf::new(4, 0.0);
        assert!((u.prob(3) - 0.25).abs() < 1e-12);
    }

    #[test]
    fn id_map_works_like_a_map() {
        let mut m: IdMap<u64, u32> = IdMap::default();
        for i in 0..1000u64 {
            m.insert(i * 7, i as u32);
        }
        assert_eq!(m.get(&700), Some(&100));
        assert_eq!(m.len(), 1000);
    }

    #[test]
    fn string_hash_is_stable() {
        assert_eq!(hash_str("tenant-1"), hash_str("tenant-1"));
        assert_ne!(hash_str("tenant-1"), hash_str("tenant-2"));
        assert_eq!(round_to(1.23456, 2), 1.23);
    }
}
