//! Named regressions for the trie.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::trie::Trie;

#[test]
fn trie_delete_prunes_dead_branches() {
    // Bug: only unmarking the word leaves "a-p-p-l-y" in the tree, so
    // starts_with("appl") stays true.
    let mut trie: Trie = ["apply", "ape"].into_iter().collect();
    assert!(trie.delete("apply"));
    assert!(!trie.starts_with("appl"));
    assert!(trie.starts_with("ap"));
    assert_eq!(trie.node_count(), 4);
}

#[test]
fn trie_delete_prefix_word_keeps_longer_words() {
    // Bug: pruning the node of "an" also cuts off "ant".
    let mut trie: Trie = ["an", "ant"].into_iter().collect();
    assert!(trie.delete("an"));
    assert!(trie.search("ant"));
    assert_eq!(trie.autocomplete("a"), vec!["ant"]);
}

#[test]
fn trie_empty_string_word() {
    // Bug: treating "" as "no word" (or starts_with("") as always true).
    let mut trie = Trie::new();
    assert!(!trie.starts_with(""));
    assert!(trie.insert(""));
    assert!(trie.search(""));
    assert_eq!(trie.len(), 1);
    assert_eq!(trie.node_count(), 1);
    assert!(trie.delete(""));
    assert!(!trie.starts_with(""));
}
