//! # Naive string matching
//!
//! Try every alignment of the pattern against the text and compare
//! character by character. The baseline every faster algorithm is measured
//! against: O(n·m) in the worst case, simple and often fine in practice.
//!
//! Author: Animesh Kumar Dubey

use super::EmptyPattern;

/// Every start index (ascending, overlaps included) where `pattern` occurs
/// in `text`.
///
/// For each start `i` in `0..=n-m` (inclusive: `i < n - m` would miss a
/// match at the very end, for example when pattern == text), compare
/// `text[i..i+m]` with the pattern, stopping at the first mismatch.
///
/// O(n·m) time in the worst case (`"aaaa…ab"` in `"aaaa…a"`), O(1) extra
/// space besides the output.
///
/// # Errors
/// [`EmptyPattern`] if `pattern` is empty.
///
/// ```
/// use dsa::algorithms::stringmatching::naive::naive_search;
/// assert_eq!(naive_search("aaaa", "aa"), Ok(vec![0, 1, 2]));
/// ```
pub fn naive_search(text: &str, pattern: &str) -> Result<Vec<usize>, EmptyPattern> {
    let (text, pattern) = (text.as_bytes(), pattern.as_bytes());
    if pattern.is_empty() {
        return Err(EmptyPattern);
    }
    if pattern.len() > text.len() {
        return Ok(Vec::new());
    }
    Ok((0..=text.len() - pattern.len())
        .filter(|&i| text[i..i + pattern.len()] == *pattern)
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_all_occurrences() {
        assert_eq!(naive_search("abracadabra", "abra"), Ok(vec![0, 7]));
    }

    #[test]
    fn overlapping_matches() {
        assert_eq!(naive_search("aaaaa", "aaa"), Ok(vec![0, 1, 2]));
    }

    #[test]
    fn whole_text_and_last_position() {
        assert_eq!(naive_search("abc", "abc"), Ok(vec![0]));
        assert_eq!(naive_search("xxab", "ab"), Ok(vec![2]));
    }

    #[test]
    fn no_match_and_long_pattern() {
        assert_eq!(naive_search("abc", "d"), Ok(vec![]));
        assert_eq!(naive_search("ab", "abc"), Ok(vec![]));
        assert_eq!(naive_search("", "a"), Ok(vec![]));
    }

    #[test]
    fn empty_pattern_is_an_error() {
        assert_eq!(naive_search("abc", ""), Err(EmptyPattern));
        assert_eq!(naive_search("", ""), Err(EmptyPattern));
    }
}
