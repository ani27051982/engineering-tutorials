//! The four string search lessons (naive, KMP, Rabin-Karp, Z) agree on
//! seeded random texts over small alphabets, where matches and overlaps are
//! frequent; Manacher agrees with expand-around-centre.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::stringmatching::kmp::kmp_search;
use dsa::algorithms::stringmatching::manacher::manacher;
use dsa::algorithms::stringmatching::naive::naive_search;
use dsa::algorithms::stringmatching::rabinkarp::rabin_karp_search;
use dsa::algorithms::stringmatching::zalgorithm::z_search;

/// A random string of `len` characters drawn from `alphabet`.
fn random_string(rng: &mut SplitMix64, alphabet: &[u8], len: usize) -> String {
    (0..len)
        .map(|_| char::from(alphabet[rng.index(alphabet.len())]))
        .collect()
}

#[test]
fn more_all_four_searches_agree_on_random_strings() {
    let mut rng = SplitMix64::new(2024);
    let alphabets: [&[u8]; 3] = [b"ab", b"abc", b"a$#b"];
    let mut total_matches = 0;
    for round in 0..600 {
        let alphabet = alphabets[round % alphabets.len()];
        let len = rng.index(40);
        let text = random_string(&mut rng, alphabet, len);
        let len = 1 + rng.index(5);
        let pattern = random_string(&mut rng, alphabet, len);
        let expected = naive_search(&text, &pattern).expect("pattern is not empty");
        total_matches += expected.len();
        assert_eq!(
            kmp_search(&text, &pattern),
            Ok(expected.clone()),
            "kmp {text:?} / {pattern:?}"
        );
        assert_eq!(
            rabin_karp_search(&text, &pattern),
            Ok(expected.clone()),
            "rabin-karp {text:?} / {pattern:?}"
        );
        assert_eq!(
            z_search(&text, &pattern),
            Ok(expected),
            "z {text:?} / {pattern:?}"
        );
    }
    assert!(
        total_matches > 1000,
        "the test should exercise many matches"
    );
}

#[test]
fn more_pattern_cut_from_the_text_is_always_found() {
    let mut rng = SplitMix64::new(7);
    for _ in 0..300 {
        let len = 1 + rng.index(50);
        let text = random_string(&mut rng, b"xyz", len);
        let start = rng.index(text.len());
        let end = start + 1 + rng.index(text.len() - start);
        let pattern = &text[start..end];
        for found in [
            naive_search(&text, pattern),
            kmp_search(&text, pattern),
            rabin_karp_search(&text, pattern),
            z_search(&text, pattern),
        ] {
            assert!(
                found.unwrap().contains(&start),
                "{pattern:?} at {start} in {text:?}"
            );
        }
    }
}

#[test]
fn more_manacher_agrees_with_expand_around_centre() {
    /// O(n²): try both kinds of centre, keep the leftmost longest.
    fn expand_around_centre(s: &str) -> &str {
        let b = s.as_bytes();
        let (mut best_start, mut best_len) = (0, 0);
        for centre in 0..2 * b.len() {
            let (mut lo, mut hi) = (centre / 2, centre / 2 + centre % 2);
            while hi < b.len() && b[lo] == b[hi] {
                let len = hi - lo + 1;
                if len > best_len || (len == best_len && lo < best_start) {
                    (best_start, best_len) = (lo, len);
                }
                if lo == 0 {
                    break;
                }
                lo -= 1;
                hi += 1;
            }
        }
        &s[best_start..best_start + best_len]
    }
    let mut rng = SplitMix64::new(99);
    for _ in 0..500 {
        let len = rng.index(30);
        let text = random_string(&mut rng, b"ab#", len);
        assert_eq!(manacher(&text), expand_around_centre(&text), "{text:?}");
    }
}
