//! # Strings: a string builder and classic string functions
//!
//! Strings are arrays of characters, so the array lessons apply: appending
//! one character at a time to an immutable string copies the whole string
//! each time (O(n²) for n appends), which is why every language has a
//! growable buffer. The [`builder`] variant implements one with an explicit,
//! doubling capacity.
//!
//! The functions in this file are the interview classics, each a single
//! pass with the right helper structure:
//!
//! | Function | Idea | Time |
//! |---|---|---|
//! | [`reverse_words`] | split on spaces, drop empty pieces, reverse | O(n) |
//! | [`is_anagram`] | count characters up for one string, down for the other | O(n) |
//! | [`rle_encode`] | walk runs of equal characters, write count + character | O(n) |
//! | [`rle_decode`] | parse count, then one character, repeat | O(output) |
//! | [`longest_common_prefix`] | shrink a candidate prefix against each string | O(total length) |
//!
//! ## Characters in Rust
//!
//! A Rust `String` is UTF-8 bytes, and one character (`char`) can take 1 to
//! 4 bytes, so `s[i]` does not exist: indexing by byte could split a
//! character. These functions work on `char`s (`s.chars()`), which makes
//! them correct for any Unicode text, not only ASCII.
//!
//! Author: Animesh Kumar Dubey

pub mod builder;

use std::collections::HashMap;
use std::fmt;

/// The words of `s` in reverse order, joined by single spaces. A word is a
/// maximal run of characters other than `' '` (only the space separates;
/// tabs are part of words), so leading, trailing and repeated spaces
/// disappear. O(n).
///
/// ```
/// use dsa::datastructures::string::reverse_words;
///
/// assert_eq!(reverse_words("  the sky   is blue "), "blue is sky the");
/// assert_eq!(reverse_words("   "), "");
/// ```
pub fn reverse_words(s: &str) -> String {
    // `split(' ')` yields "" between consecutive spaces; filtering those out
    // is what collapses runs of spaces.
    let words: Vec<&str> = s.split(' ').filter(|w| !w.is_empty()).collect();
    words.into_iter().rev().collect::<Vec<_>>().join(" ")
}

/// `true` if `a` and `b` contain the same characters the same number of
/// times. Case-sensitive; spaces and punctuation count. O(n) with a count
/// table (sorting both strings would be O(n log n)).
///
/// ```
/// use dsa::datastructures::string::is_anagram;
///
/// assert!(is_anagram("listen", "silent"));
/// assert!(!is_anagram("Listen", "silent")); // case-sensitive
/// assert!(!is_anagram("aab", "abb")); // same letters, different counts
/// ```
pub fn is_anagram(a: &str, b: &str) -> bool {
    let mut counts: HashMap<char, i64> = HashMap::new();
    for ch in a.chars() {
        *counts.entry(ch).or_insert(0) += 1;
    }
    for ch in b.chars() {
        *counts.entry(ch).or_insert(0) -= 1;
    }
    counts.values().all(|&c| c == 0)
}

/// Why a run-length operation failed. `index` is a character position.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RleError {
    /// [`rle_encode`] input contains a digit, so the output could not be
    /// decoded unambiguously (`"1"` would encode as `"11"`).
    DigitInInput {
        /// Position of the first digit.
        index: usize,
    },
    /// [`rle_decode`] expected a count but found another character.
    MissingCount {
        /// Position where a count should start.
        index: usize,
    },
    /// [`rle_decode`] found a count of 0, a count with a leading zero, or a
    /// count too large to represent.
    BadCount {
        /// Position where the count starts.
        index: usize,
    },
    /// [`rle_decode`] input ends with a count and no character to repeat.
    CountWithoutCharacter {
        /// Position where the dangling count starts.
        index: usize,
    },
}

impl fmt::Display for RleError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            RleError::DigitInInput { index } => {
                write!(f, "digit at {index}: digits cannot be run-length encoded")
            }
            RleError::MissingCount { index } => write!(f, "expected a count at {index}"),
            RleError::BadCount { index } => {
                write!(
                    f,
                    "count at {index} is 0, has a leading zero or is too large"
                )
            }
            RleError::CountWithoutCharacter { index } => {
                write!(f, "count at {index} has no character after it")
            }
        }
    }
}

impl std::error::Error for RleError {}

/// Run-length encoding: every run of equal characters becomes its decimal
/// length followed by the character, counts of 1 included:
/// `"aaabcc"` → `"3a1b2c"`, twelve `a`s → `"12a"`. O(n).
///
/// ```
/// use dsa::datastructures::string::{rle_decode, rle_encode};
///
/// let encoded = rle_encode("aaabcc").unwrap();
/// assert_eq!(encoded, "3a1b2c");
/// assert_eq!(rle_decode(&encoded).unwrap(), "aaabcc");
/// assert!(rle_encode("a1").is_err());
/// ```
///
/// # Errors
/// [`RleError::DigitInInput`] if `s` contains an ASCII digit.
pub fn rle_encode(s: &str) -> Result<String, RleError> {
    if let Some(index) = s.chars().position(|c| c.is_ascii_digit()) {
        return Err(RleError::DigitInInput { index });
    }
    let mut out = String::new();
    let mut chars = s.chars().peekable();
    while let Some(ch) = chars.next() {
        let mut run = 1;
        while chars.next_if_eq(&ch).is_some() {
            run += 1;
        }
        out.push_str(&run.to_string());
        out.push(ch);
    }
    Ok(out)
}

/// Inverse of [`rle_encode`]. The input must match
/// `([1-9][0-9]* non-digit)*`; adjacent runs of the same character are
/// fine (`"2a1a"` → `"aaa"`). O(length of the output).
///
/// # Errors
/// [`RleError::MissingCount`], [`RleError::BadCount`] (0, leading zero or
/// overflow) or [`RleError::CountWithoutCharacter`] (trailing digits).
pub fn rle_decode(s: &str) -> Result<String, RleError> {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if !chars[i].is_ascii_digit() {
            return Err(RleError::MissingCount { index: i });
        }
        if chars[i] == '0' {
            return Err(RleError::BadCount { index: i });
        }
        let start = i;
        let mut count: usize = 0;
        while let Some(digit) = chars.get(i).and_then(|c| c.to_digit(10)) {
            count = count
                .checked_mul(10)
                .and_then(|c| c.checked_add(digit as usize))
                .ok_or(RleError::BadCount { index: start })?;
            i += 1;
        }
        let Some(&ch) = chars.get(i) else {
            return Err(RleError::CountWithoutCharacter { index: start });
        };
        out.extend(std::iter::repeat_n(ch, count));
        i += 1;
    }
    Ok(out)
}

/// The longest string that is a prefix of every string in `strings`; `""`
/// for an empty slice. Case-sensitive. O(total length): the candidate only
/// ever shrinks.
///
/// ```
/// use dsa::datastructures::string::longest_common_prefix;
///
/// assert_eq!(longest_common_prefix(&["flower", "flow", "flight"]), "fl");
/// assert_eq!(longest_common_prefix(&["dog", "racecar"]), "");
/// ```
pub fn longest_common_prefix<S: AsRef<str>>(strings: &[S]) -> String {
    let Some((first, rest)) = strings.split_first() else {
        return String::new();
    };
    let mut prefix: &str = first.as_ref();
    for s in rest {
        // Byte length of the shared prefix, measured in whole characters.
        let shared: usize = prefix
            .chars()
            .zip(s.as_ref().chars())
            .take_while(|(a, b)| a == b)
            .map(|(a, _)| a.len_utf8())
            .sum();
        prefix = &prefix[..shared];
    }
    prefix.to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reverse_words_collapses_spaces_only() {
        assert_eq!(reverse_words("hello"), "hello");
        assert_eq!(reverse_words(""), "");
        assert_eq!(reverse_words("a  b"), "b a");
        assert_eq!(reverse_words("x\ty z"), "z x\ty");
    }

    #[test]
    fn anagrams() {
        assert!(is_anagram("", ""));
        assert!(is_anagram("dormitory", "dirtyroom"));
        assert!(!is_anagram("a gentleman", "elegantman"), "spaces count");
        assert!(!is_anagram("ab", "abc"));
        assert!(is_anagram("ünï", "ïün"));
    }

    #[test]
    fn rle_encode_writes_count_one_and_multi_digit_counts() {
        assert_eq!(rle_encode("").unwrap(), "");
        assert_eq!(rle_encode("abc").unwrap(), "1a1b1c");
        assert_eq!(rle_encode(&"a".repeat(12)).unwrap(), "12a");
        assert_eq!(rle_encode("aAa").unwrap(), "1a1A1a");
        assert_eq!(rle_encode("ab3"), Err(RleError::DigitInInput { index: 2 }));
    }

    #[test]
    fn rle_decode_grammar() {
        assert_eq!(rle_decode("12a1b").unwrap(), format!("{}b", "a".repeat(12)));
        assert_eq!(rle_decode("2a1a").unwrap(), "aaa");
        assert_eq!(rle_decode("").unwrap(), "");
        assert_eq!(rle_decode("a"), Err(RleError::MissingCount { index: 0 }));
        assert_eq!(rle_decode("0a"), Err(RleError::BadCount { index: 0 }));
        assert_eq!(rle_decode("1a05b"), Err(RleError::BadCount { index: 2 }));
        assert_eq!(
            rle_decode("3a2"),
            Err(RleError::CountWithoutCharacter { index: 2 })
        );
        assert!(rle_decode("99999999999999999999999a").is_err());
        assert!(rle_decode("2a3")
            .unwrap_err()
            .to_string()
            .contains("no character"));
    }

    #[test]
    fn longest_common_prefix_cases() {
        let none: [&str; 0] = [];
        assert_eq!(longest_common_prefix(&none), "");
        assert_eq!(longest_common_prefix(&["alone"]), "alone");
        assert_eq!(longest_common_prefix(&["", "abc"]), "");
        assert_eq!(longest_common_prefix(&["Abc", "abc"]), "");
        assert_eq!(
            longest_common_prefix(&[String::from("même"), String::from("mêlée")]),
            "mê"
        );
    }
}
