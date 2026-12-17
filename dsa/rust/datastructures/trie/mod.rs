//! # Trie (prefix tree)
//!
//! A tree where each edge is labelled with one character and each node
//! stands for the string spelled by the path from the root. A node is
//! marked when that string is a stored word. Words that share a prefix share
//! the nodes of that prefix, so "car", "card" and "care" use six nodes
//! including the root, and every question about a prefix starts by walking
//! down it, at a cost that depends on the prefix length `L`, not on how
//! many words are stored.
//!
//! ```text
//!   (root)
//!     └─ c ─ a ─ r*
//!                ├─ d*
//!                └─ e*        * = end of a stored word
//! ```
//!
//! Children are kept in a `BTreeMap<char, Node>`, not an array of 26: any
//! character works (upper case, digits, punctuation), and the map iterates
//! in character order, so autocompletion comes out **sorted for free**
//! (ASCII order: `"Band" < "b" < "ban"`). The empty string is a valid word,
//! stored by marking the root.
//!
//! Each node also counts the stored words in its subtree, so
//! `count_prefix` is O(L) instead of a walk over the subtree.
//!
//! **Deleting** a word unmarks its node and then **prunes** every node that
//! no longer leads to a stored word (no mark, no children), bottom-up. Without
//! pruning, dead branches would make `starts_with` answer `true` for
//! prefixes of deleted words. A deleted word that is a prefix of another
//! ("an" under "ant") only loses its mark.
//!
//! | Operation | Time |
//! |---|---|
//! | `insert`, `search`, `starts_with`, `count_prefix`, `delete` | O(L) (times log σ for the child map, σ = alphabet size) |
//! | `autocomplete(prefix)` | O(L + size of the prefix's subtree) |
//! | `len` | O(1) |
//! | `node_count` | O(nodes) |
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;

#[derive(Debug, Clone, Default)]
struct Node {
    children: BTreeMap<char, Node>,
    /// The path to this node spells a stored word.
    is_word: bool,
    /// Stored words in this subtree (this node included).
    words_below: usize,
}

/// A prefix tree of strings.
///
/// Invariants (true after every public method returns):
/// * Every non-root node lies on the path of at least one stored word
///   (pruning), so `node_count() == 1 + number of distinct non-empty
///   prefixes of the stored words`.
/// * `words_below` of every node equals the marked nodes in its subtree;
///   the root's equals `len()`.
///
/// ```
/// use dsa::datastructures::trie::Trie;
///
/// let mut trie: Trie = ["car", "card", "care", "dog"].into_iter().collect();
/// assert!(trie.search("car"));
/// assert!(!trie.search("ca"));
/// assert!(trie.starts_with("ca"));
/// assert_eq!(trie.count_prefix("car"), 3);
/// assert_eq!(trie.autocomplete("car"), vec!["car", "card", "care"]);
/// assert!(trie.delete("card"));
/// assert_eq!(trie.autocomplete("car"), vec!["car", "care"]);
/// ```
#[derive(Debug, Clone, Default)]
pub struct Trie {
    root: Node,
}

impl Trie {
    /// Creates an empty trie: just the root. O(1).
    pub fn new() -> Self {
        Self::default()
    }

    /// Number of stored words. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.root.words_below
    }

    /// `true` when no word is stored (the empty string counts as a word).
    /// O(1).
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Stores `word`; returns `false` if it was already stored. O(L).
    pub fn insert(&mut self, word: &str) -> bool {
        if self.search(word) {
            return false;
        }
        // The word is new, so every node on its path gains one word below.
        let mut node = &mut self.root;
        node.words_below += 1;
        for ch in word.chars() {
            node = node.children.entry(ch).or_default();
            node.words_below += 1;
        }
        node.is_word = true;
        true
    }

    /// `true` if `word` itself is stored. O(L).
    pub fn search(&self, word: &str) -> bool {
        self.walk(word).is_some_and(|n| n.is_word)
    }

    /// `true` if some stored word starts with `prefix`. O(L).
    ///
    /// Thanks to pruning, reaching the prefix's node almost always means a
    /// word lies below it. The one exception is the root of an empty trie,
    /// which exists with no word under it, so the answer is read from the
    /// word counter: `starts_with("")` on an empty trie is `false`.
    pub fn starts_with(&self, prefix: &str) -> bool {
        self.count_prefix(prefix) > 0
    }

    /// Number of stored words that start with `prefix` (`""` gives `len()`).
    /// O(L) thanks to the per-node counters.
    pub fn count_prefix(&self, prefix: &str) -> usize {
        self.walk(prefix).map_or(0, |n| n.words_below)
    }

    /// Every stored word that starts with `prefix`, the prefix itself
    /// included if stored, sorted by character code. O(L + subtree size).
    pub fn autocomplete(&self, prefix: &str) -> Vec<String> {
        fn collect(node: &Node, spelled: &mut String, out: &mut Vec<String>) {
            if node.is_word {
                out.push(spelled.clone());
            }
            // BTreeMap iterates in key order: the output is sorted.
            for (&ch, child) in &node.children {
                spelled.push(ch);
                collect(child, spelled, out);
                spelled.pop();
            }
        }
        let mut out = Vec::new();
        if let Some(node) = self.walk(prefix) {
            collect(node, &mut prefix.to_owned(), &mut out);
        }
        out
    }

    /// Removes `word`; returns whether it was stored. Then prunes every node
    /// that no longer lies on the path of a stored word (the root stays).
    /// O(L).
    pub fn delete(&mut self, word: &str) -> bool {
        /// Unmarks the word below `node` and returns whether it was there;
        /// on the way back up, decrements counters and drops dead children.
        fn delete(node: &mut Node, rest: &[char]) -> bool {
            let Some((&first, tail)) = rest.split_first() else {
                if !node.is_word {
                    return false;
                }
                node.is_word = false;
                node.words_below -= 1;
                return true;
            };
            let Some(child) = node.children.get_mut(&first) else {
                return false;
            };
            if !delete(child, tail) {
                return false;
            }
            if child.words_below == 0 {
                // No stored word passes through this child any more.
                node.children.remove(&first);
            }
            node.words_below -= 1;
            true
        }
        let chars: Vec<char> = word.chars().collect();
        delete(&mut self.root, &chars)
    }

    /// Number of nodes, root included. O(nodes).
    pub fn node_count(&self) -> usize {
        fn count(node: &Node) -> usize {
            1 + node.children.values().map(count).sum::<usize>()
        }
        count(&self.root)
    }

    /// The node spelled by `s`, if every character has an edge. O(L).
    fn walk(&self, s: &str) -> Option<&Node> {
        let mut node = &self.root;
        for ch in s.chars() {
            node = node.children.get(&ch)?;
        }
        Some(node)
    }
}

impl<'a> FromIterator<&'a str> for Trie {
    /// Inserts every word.
    fn from_iter<I: IntoIterator<Item = &'a str>>(iter: I) -> Self {
        let mut trie = Self::new();
        for word in iter {
            trie.insert(word);
        }
        trie
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_trie() {
        let mut trie = Trie::new();
        assert!(trie.is_empty());
        assert!(!trie.search(""));
        assert!(!trie.starts_with(""));
        assert_eq!(trie.count_prefix(""), 0);
        assert!(trie.autocomplete("").is_empty());
        assert!(!trie.delete("a"));
        assert_eq!(trie.node_count(), 1);
    }

    #[test]
    fn empty_string_is_a_word() {
        let mut trie = Trie::new();
        assert!(trie.insert(""));
        assert!(!trie.insert(""));
        assert!(trie.search(""));
        assert!(trie.starts_with(""));
        assert_eq!(trie.autocomplete(""), vec![""]);
        assert_eq!(trie.node_count(), 1);
        assert!(trie.delete(""));
        assert!(trie.is_empty());
    }

    #[test]
    fn insert_search_and_prefixes() {
        let mut trie: Trie = ["apple", "app", "apply", "bat"].into_iter().collect();
        assert!(!trie.insert("app"));
        assert_eq!(trie.len(), 4);
        assert!(trie.search("app") && !trie.search("ap"));
        assert!(trie.starts_with("ap") && !trie.starts_with("c"));
        assert_eq!(trie.count_prefix("app"), 3);
        assert_eq!(trie.count_prefix(""), 4);
        // root + a,ap,app,appl,apple,apply + b,ba,bat
        assert_eq!(trie.node_count(), 10);
    }

    #[test]
    fn autocomplete_is_sorted_by_character_code() {
        let trie: Trie = ["ban", "Band", "b", "banana", "bandana"]
            .into_iter()
            .collect();
        assert_eq!(
            trie.autocomplete(""),
            vec!["Band", "b", "ban", "banana", "bandana"]
        );
        assert_eq!(trie.autocomplete("ban"), vec!["ban", "banana", "bandana"]);
        assert!(trie.autocomplete("x").is_empty());
    }

    #[test]
    fn delete_prunes_dead_branches() {
        let mut trie: Trie = ["apple", "apply"].into_iter().collect();
        assert!(trie.delete("apply"));
        assert!(!trie.starts_with("apply"));
        assert!(trie.starts_with("appl"));
        assert!(trie.delete("apple"));
        assert!(!trie.starts_with("appl"));
        assert!(!trie.starts_with("a"));
        assert_eq!(trie.node_count(), 1);
    }

    #[test]
    fn delete_prefix_word_keeps_longer_words() {
        let mut trie: Trie = ["an", "ant"].into_iter().collect();
        assert!(trie.delete("an"));
        assert!(!trie.search("an"));
        assert!(trie.search("ant"));
        assert!(trie.starts_with("an"));
        assert_eq!(trie.node_count(), 4);
        assert!(!trie.delete("an"), "already gone");
        assert!(!trie.delete("a"), "a prefix, never a word");
    }

    #[test]
    fn non_ascii_characters_work() {
        let trie: Trie = ["über", "uber", "ü"].into_iter().collect();
        assert_eq!(trie.autocomplete("ü"), vec!["ü", "über"]);
    }
}
