//! Trie + sorting: `autocomplete(prefix)` must equal "sort the distinct
//! words, keep those that start with the prefix", and `count_prefix` /
//! `starts_with` must agree with the same filter, also after deletions.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::datastructures::trie::Trie;
use std::collections::BTreeSet;

/// A random word over a small alphabet (upper case included), so that many
/// words share prefixes; length 0 to 5, so "" appears too.
fn word(rng: &mut SplitMix64) -> String {
    let alphabet = ['a', 'b', 'c', 'A', 'B'];
    let len = rng.index(6);
    (0..len)
        .map(|_| alphabet[rng.index(alphabet.len())])
        .collect()
}

fn filtered(words: &BTreeSet<String>, prefix: &str) -> Vec<String> {
    let all: Vec<String> = words.iter().cloned().collect();
    merge_sort(&all)
        .into_iter()
        .filter(|w| w.starts_with(prefix))
        .collect()
}

#[test]
fn autocomplete_equals_filtering_a_sorted_word_list() {
    let mut rng = SplitMix64::new(201);
    let mut trie = Trie::new();
    let mut words = BTreeSet::new();
    for round in 0..400 {
        let w = word(&mut rng);
        if round % 3 == 2 {
            assert_eq!(trie.delete(&w), words.remove(&w), "delete {w:?}");
        } else {
            assert_eq!(trie.insert(&w), words.insert(w.clone()), "insert {w:?}");
        }
        let prefix = word(&mut rng);
        let prefix = &prefix[..prefix.len().min(2)];
        let expected = filtered(&words, prefix);
        assert_eq!(trie.autocomplete(prefix), expected, "prefix {prefix:?}");
        assert_eq!(trie.count_prefix(prefix), expected.len());
        assert_eq!(trie.starts_with(prefix), !expected.is_empty());
        assert_eq!(trie.len(), words.len());
    }
}

#[test]
fn node_count_is_one_plus_distinct_prefixes() {
    let mut rng = SplitMix64::new(202);
    let mut trie = Trie::new();
    let mut words = BTreeSet::new();
    for round in 0..300 {
        let w = word(&mut rng);
        if round % 4 == 3 {
            trie.delete(&w);
            words.remove(&w);
        } else {
            trie.insert(&w);
            words.insert(w);
        }
        let prefixes: BTreeSet<&str> = words
            .iter()
            .flat_map(|w| (1..=w.len()).map(move |k| &w[..k]))
            .collect();
        assert_eq!(trie.node_count(), 1 + prefixes.len());
    }
}
