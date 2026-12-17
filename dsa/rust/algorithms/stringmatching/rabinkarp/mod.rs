//! # Rabin-Karp
//!
//! Compare a *hash* of each text window with the pattern's hash, and only
//! compare characters when the hashes agree. A rolling hash updates the
//! window's hash in O(1) as it slides. O(n + m) expected, O(n·m) worst
//! case (when many windows collide).
//!
//! Author: Animesh Kumar Dubey

use super::EmptyPattern;

/// The hash base: one "digit" per possible byte value.
pub const BASE: u64 = 256;
/// The hash modulus, a prime. Every intermediate value stays below
/// `MODULUS * 256 + 255 < 2^53`, so the same hash is exact in every
/// language of this course (including R doubles and JavaScript numbers).
pub const MODULUS: u64 = 1_000_000_007;

/// Polynomial hash of `s`, Horner form: `h = 0`, then for every byte
/// `h = (h * 256 + byte) mod 1_000_000_007`. `"" -> 0`.
///
/// O(len) time, O(1) space.
///
/// ```
/// use dsa::algorithms::stringmatching::rabinkarp::rabin_karp_hash;
/// assert_eq!(rabin_karp_hash("ab"), 97 * 256 + 98);
/// ```
pub fn rabin_karp_hash(s: &str) -> u64 {
    s.bytes()
        .fold(0, |h, b| (h * BASE + u64::from(b)) % MODULUS)
}

/// Every start index (ascending, overlaps included) where `pattern` occurs
/// in `text`, by rolling hash.
///
/// 1. Hash the pattern and the first window `text[0..m]`.
/// 2. For each window start `i`: if the hashes are equal, the window is
///    only a **candidate**: verify it byte by byte, because different
///    strings can share a hash (reporting unverified hits is the classic
///    bug).
/// 3. Roll to the next window: remove the leaving byte's contribution
///    `out · 256^(m-1)`, shift, add the entering byte:
///    `h = ((h + MODULUS - out · high mod MODULUS) · 256 + in) mod MODULUS`.
///    Adding `MODULUS` before subtracting keeps the value in `[0, MODULUS)`
///    with unsigned arithmetic, where other languages must fix up a
///    negative `%` result.
///
/// O(n + m) expected time, O(n·m) worst case (every window a collision),
/// O(1) extra space besides the output.
///
/// # Errors
/// [`EmptyPattern`] if `pattern` is empty.
///
/// ```
/// use dsa::algorithms::stringmatching::rabinkarp::rabin_karp_search;
/// assert_eq!(rabin_karp_search("abracadabra", "abra"), Ok(vec![0, 7]));
/// ```
pub fn rabin_karp_search(text: &str, pattern: &str) -> Result<Vec<usize>, EmptyPattern> {
    if pattern.is_empty() {
        return Err(EmptyPattern);
    }
    let (t, p) = (text.as_bytes(), pattern.as_bytes());
    let (n, m) = (t.len(), p.len());
    if m > n {
        return Ok(Vec::new());
    }
    // Weight of a window's first byte: 256^(m-1) mod MODULUS.
    let high = (1..m).fold(1, |acc, _| acc * BASE % MODULUS);
    let pattern_hash = rabin_karp_hash(pattern);
    let mut window_hash = t[..m]
        .iter()
        .fold(0, |h, &b| (h * BASE + u64::from(b)) % MODULUS);
    let mut matches = Vec::new();
    for i in 0..=n - m {
        if window_hash == pattern_hash && t[i..i + m] == *p {
            matches.push(i);
        }
        if i + m < n {
            let leaving = u64::from(t[i]) * high % MODULUS;
            let without = (window_hash + MODULUS - leaving) % MODULUS;
            window_hash = (without * BASE + u64::from(t[i + m])) % MODULUS;
        }
    }
    Ok(matches)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hash_values() {
        assert_eq!(rabin_karp_hash(""), 0);
        assert_eq!(rabin_karp_hash("a"), 97);
        assert_eq!(rabin_karp_hash("abc"), (97 * 256 + 98) * 256 + 99);
        assert!(rabin_karp_hash("a long string that wraps the modulus") < MODULUS);
    }

    #[test]
    fn rolling_hash_matches_direct_hash() {
        let text = "the quick brown fox jumps over the lazy dog";
        for m in 1..8 {
            let pattern = &text[20..20 + m];
            let expected: Vec<usize> = (0..=text.len() - m)
                .filter(|&i| &text[i..i + m] == pattern)
                .collect();
            assert_eq!(rabin_karp_search(text, pattern), Ok(expected));
        }
    }

    #[test]
    fn hash_collisions_are_verified() {
        // Two different 6-letter strings with the same hash.
        assert_eq!(rabin_karp_hash("cavsow"), rabin_karp_hash("wxuuev"));
        // Without verification the two "cavsow" windows would be reported too.
        assert_eq!(
            rabin_karp_search("cavsowwxuuevcavsow", "wxuuev"),
            Ok(vec![6])
        );
    }

    #[test]
    fn overlapping_and_edges() {
        assert_eq!(rabin_karp_search("aaaa", "aa"), Ok(vec![0, 1, 2]));
        assert_eq!(rabin_karp_search("abc", "abc"), Ok(vec![0]));
        assert_eq!(rabin_karp_search("ab", "abc"), Ok(vec![]));
        assert_eq!(rabin_karp_search("abc", ""), Err(EmptyPattern));
    }
}
