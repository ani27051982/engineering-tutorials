//! `algorithms/stringmatching.json`: the shared `search` cases run through
//! all four search algorithms (naive, KMP, Rabin-Karp, Z), plus the KMP
//! prefix function, the Rabin-Karp hash, the Z-array and Manacher.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, list, load, result, text, usizes};
use dsa::algorithms::stringmatching::kmp::{kmp_search, prefix_function};
use dsa::algorithms::stringmatching::manacher::manacher;
use dsa::algorithms::stringmatching::naive::naive_search;
use dsa::algorithms::stringmatching::rabinkarp::{rabin_karp_hash, rabin_karp_search};
use dsa::algorithms::stringmatching::zalgorithm::{z_array, z_search};
use dsa::algorithms::stringmatching::EmptyPattern;

/// One search function as the fixture sees it.
type Search = fn(&str, &str) -> Result<Vec<usize>, EmptyPattern>;

#[test]
fn search_fixture_every_algorithm() {
    let searches: [(&str, Search); 4] = [
        ("naive_search", naive_search),
        ("kmp_search", kmp_search),
        ("rabin_karp_search", rabin_karp_search),
        ("z_search", z_search),
    ];
    let fixture = load("algorithms/stringmatching.json");
    let cases = list(&fixture, "search");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let (haystack, pattern) = (text(field(case, "text")), text(field(case, "pattern")));
        for (search_name, search) in searches {
            assert_eq!(
                &result(search(haystack, pattern)),
                field(case, "expected"),
                "{search_name}/{name}"
            );
        }
    }
}

#[test]
fn prefix_function_fixture() {
    let fixture = load("algorithms/stringmatching.json");
    for case in list(&fixture, "prefix_function") {
        let pattern = text(field(case, "pattern"));
        assert_eq!(
            prefix_function(pattern),
            usizes(field(case, "expected")),
            "prefix_function({pattern:?})"
        );
    }
}

#[test]
fn rabin_karp_hash_fixture() {
    let fixture = load("algorithms/stringmatching.json");
    for case in list(&fixture, "rabin_karp_hash") {
        let input = text(field(case, "text"));
        assert_eq!(
            rabin_karp_hash(input) as i64,
            int(field(case, "expected")),
            "rabin_karp_hash({input:?})"
        );
    }
}

#[test]
fn z_array_fixture() {
    let fixture = load("algorithms/stringmatching.json");
    for case in list(&fixture, "z_array") {
        let input = text(field(case, "text"));
        assert_eq!(
            z_array(input),
            usizes(field(case, "expected")),
            "z_array({input:?})"
        );
    }
}

#[test]
fn manacher_fixture() {
    let fixture = load("algorithms/stringmatching.json");
    for case in list(&fixture, "manacher") {
        let input = text(field(case, "text"));
        assert_eq!(
            manacher(input),
            text(field(case, "expected")),
            "manacher({input:?})"
        );
    }
}
