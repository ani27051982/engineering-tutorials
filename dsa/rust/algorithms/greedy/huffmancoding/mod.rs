//! # Huffman coding
//!
//! An optimal prefix-free binary code: frequent symbols get short codes,
//! rare ones long codes, and no code is a prefix of another, so a bit
//! stream decodes unambiguously. Greedy: repeatedly merge the two least
//! frequent subtrees. O(n log n) with a binary heap.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Reverse;
use std::collections::{BinaryHeap, HashSet};
use std::fmt;

/// Why [`huffman_codes`] rejected its input.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HuffmanError {
    /// The frequency table is empty.
    NoSymbols,
    /// A symbol has frequency zero or less.
    NonPositiveFrequency {
        /// The symbol.
        symbol: String,
        /// Its frequency.
        frequency: i64,
    },
    /// The same symbol appears twice.
    DuplicateSymbol(String),
}

impl fmt::Display for HuffmanError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::NoSymbols => write!(f, "no symbols to encode"),
            Self::NonPositiveFrequency { symbol, frequency } => {
                write!(
                    f,
                    "symbol {symbol:?} has non-positive frequency {frequency}"
                )
            }
            Self::DuplicateSymbol(symbol) => write!(f, "symbol {symbol:?} appears twice"),
        }
    }
}

impl std::error::Error for HuffmanError {}

/// One node of the code tree, stored in an arena (`Vec`) and referred to by
/// index, which avoids `Box`/`Rc` juggling.
struct Node {
    /// `Some(i)` for the leaf of input symbol `i`, `None` for a merge.
    symbol: Option<usize>,
    /// Children of an internal node: (bit '0' side, bit '1' side).
    children: Option<(usize, usize)>,
}

/// The Huffman code of every symbol, **in input order**, as
/// `(symbol, code)` pairs where `code` is a string of `'0'` and `'1'`.
///
/// **Canonical tie-break**, so every language builds the same tree:
/// * every node gets a *creation number*: leaves `0..n` in input order,
///   then each merged node the next number when it is created;
/// * the min-heap is ordered by `(frequency, creation number)`, a total
///   order, so the result does not depend on how a heap breaks ties;
/// * pop `x`, then `y`; the new node has **left = x (bit 0), right = y (bit 1)**;
/// * a lone symbol gets the code `"0"` (an empty code could not be sent).
///
/// **Why greedy is optimal:** the two rarest symbols can always be siblings
/// at the deepest level of some optimal tree; merging them reduces the
/// problem to one symbol fewer, with the same argument again.
///
/// O(n log n) time (n heap operations), O(n) space for the tree.
///
/// # Errors
/// [`HuffmanError`] for an empty table, a frequency `<= 0` or a duplicate
/// symbol.
///
/// ```
/// use dsa::algorithms::greedy::huffmancoding::huffman_codes;
/// let codes = huffman_codes(&[("a", 1), ("b", 1), ("c", 2)]).unwrap();
/// let codes: Vec<(&str, &str)> = codes.iter().map(|(s, c)| (s.as_str(), c.as_str())).collect();
/// assert_eq!(codes, vec![("a", "10"), ("b", "11"), ("c", "0")]);
/// ```
pub fn huffman_codes(freqs: &[(&str, i64)]) -> Result<Vec<(String, String)>, HuffmanError> {
    validate(freqs)?;
    let n = freqs.len();
    if n == 1 {
        return Ok(vec![(freqs[0].0.to_string(), "0".to_string())]);
    }

    let mut nodes: Vec<Node> = (0..n)
        .map(|i| Node {
            symbol: Some(i),
            children: None,
        })
        .collect();
    // Heap entries are (frequency, creation number); the creation number is
    // also the node's index in `nodes`. Reverse turns the max-heap into a
    // min-heap. u128 cannot overflow: at most n * i64::MAX.
    let mut heap: BinaryHeap<Reverse<(u128, usize)>> = freqs
        .iter()
        .enumerate()
        .map(|(i, &(_, f))| Reverse((u128::from(f.unsigned_abs()), i)))
        .collect();
    while let (Some(Reverse((fx, x))), Some(Reverse((fy, y)))) = (heap.pop(), heap.pop()) {
        let created = nodes.len();
        nodes.push(Node {
            symbol: None,
            children: Some((x, y)),
        });
        heap.push(Reverse((fx + fy, created)));
    }
    // The loop ends after popping the root alone; it is the last node made.
    let root = nodes.len() - 1;

    // Walk the tree with an explicit stack (a skewed tree is n levels deep).
    let mut codes = vec![String::new(); n];
    let mut stack = vec![(root, String::new())];
    while let Some((index, prefix)) = stack.pop() {
        let node = &nodes[index];
        if let Some(symbol) = node.symbol {
            codes[symbol] = prefix;
        } else if let Some((left, right)) = node.children {
            stack.push((right, format!("{prefix}1")));
            stack.push((left, format!("{prefix}0")));
        }
    }
    Ok(freqs
        .iter()
        .zip(codes)
        .map(|(&(symbol, _), code)| (symbol.to_string(), code))
        .collect())
}

/// Total length of the encoded message: Σ frequency × code length.
/// This is the quantity Huffman's code minimises.
///
/// O(n log n) (it builds the codes).
///
/// # Errors
/// The same as [`huffman_codes`].
///
/// ```
/// use dsa::algorithms::greedy::huffmancoding::huffman_total_bits;
/// let clrs = [("a", 45), ("b", 13), ("c", 12), ("d", 16), ("e", 9), ("f", 5)];
/// assert_eq!(huffman_total_bits(&clrs), Ok(224));
/// ```
pub fn huffman_total_bits(freqs: &[(&str, i64)]) -> Result<u128, HuffmanError> {
    let codes = huffman_codes(freqs)?;
    Ok(freqs
        .iter()
        .zip(&codes)
        .map(|(&(_, f), (_, code))| u128::from(f.unsigned_abs()) * code.len() as u128)
        .sum())
}

/// Checks the table before any work: non-empty, positive frequencies,
/// distinct symbols.
fn validate(freqs: &[(&str, i64)]) -> Result<(), HuffmanError> {
    if freqs.is_empty() {
        return Err(HuffmanError::NoSymbols);
    }
    let mut seen = HashSet::new();
    for &(symbol, frequency) in freqs {
        if !seen.insert(symbol) {
            return Err(HuffmanError::DuplicateSymbol(symbol.to_string()));
        }
        if frequency <= 0 {
            return Err(HuffmanError::NonPositiveFrequency {
                symbol: symbol.to_string(),
                frequency,
            });
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn codes(freqs: &[(&str, i64)]) -> Vec<String> {
        huffman_codes(freqs)
            .expect("valid table")
            .into_iter()
            .map(|(_, code)| code)
            .collect()
    }

    fn is_prefix_free(codes: &[String]) -> bool {
        codes.iter().enumerate().all(|(i, a)| {
            codes
                .iter()
                .enumerate()
                .all(|(j, b)| i == j || !b.starts_with(a.as_str()))
        })
    }

    #[test]
    fn clrs_example() {
        let freqs = [
            ("a", 45),
            ("b", 13),
            ("c", 12),
            ("d", 16),
            ("e", 9),
            ("f", 5),
        ];
        assert_eq!(codes(&freqs), ["0", "101", "100", "111", "1101", "1100"]);
        assert_eq!(huffman_total_bits(&freqs), Ok(224));
    }

    #[test]
    fn single_symbol_gets_code_zero() {
        assert_eq!(codes(&[("x", 7)]), ["0"]);
        assert_eq!(huffman_total_bits(&[("x", 7)]), Ok(7));
    }

    #[test]
    fn leaf_ties_with_merged_node_take_the_older_node_first() {
        // After merging a+b (freq 2, creation 3), c (freq 2, creation 2) is older.
        assert_eq!(codes(&[("a", 1), ("b", 1), ("c", 2)]), ["10", "11", "0"]);
    }

    #[test]
    fn first_popped_goes_left() {
        assert_eq!(codes(&[("a", 3), ("b", 1)]), ["1", "0"]);
    }

    #[test]
    fn codes_are_prefix_free() {
        let freqs = [("a", 5), ("b", 2), ("r", 2), ("c", 1), ("d", 1), ("!", 9)];
        assert!(is_prefix_free(&codes(&freqs)));
        let skewed: Vec<(String, i64)> = (0..40).map(|i| (format!("s{i}"), 1i64 << i)).collect();
        let skewed: Vec<(&str, i64)> = skewed.iter().map(|(s, f)| (s.as_str(), *f)).collect();
        let skewed_codes = codes(&skewed);
        assert!(is_prefix_free(&skewed_codes));
        assert_eq!(
            skewed_codes[0].len(),
            39,
            "deep tree walked without recursion"
        );
    }

    #[test]
    fn errors() {
        assert_eq!(huffman_codes(&[]), Err(HuffmanError::NoSymbols));
        assert_eq!(
            huffman_codes(&[("a", 0), ("b", 1)]),
            Err(HuffmanError::NonPositiveFrequency {
                symbol: "a".into(),
                frequency: 0
            })
        );
        assert_eq!(
            huffman_codes(&[("a", 1), ("a", 2)]),
            Err(HuffmanError::DuplicateSymbol("a".into()))
        );
        assert_eq!(huffman_total_bits(&[]), Err(HuffmanError::NoSymbols));
    }

    #[test]
    fn error_messages() {
        assert_eq!(
            HuffmanError::DuplicateSymbol("q".into()).to_string(),
            "symbol \"q\" appears twice"
        );
    }
}
