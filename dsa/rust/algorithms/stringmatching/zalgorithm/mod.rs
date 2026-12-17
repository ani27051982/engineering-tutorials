//! # Z-algorithm
//!
//! The Z-array of a string gives, for every position, how long the string
//! starting there agrees with the string's own beginning. It is computed in
//! O(n) by reusing the rightmost match found so far (the *Z-box*), and it
//! turns pattern search into one Z-array of `pattern + text`.
//!
//! Author: Animesh Kumar Dubey

use super::EmptyPattern;

/// The Z-array of `s`: `z[i]` = length of the longest common prefix of `s`
/// and `s[i..]`. By this definition `z[0] = s.len()` (some texts set it to
/// 0 by convention; this course does not). `"" -> []`.
///
/// Keep `[left, right)`, the match `s[left..right] == s[0..right-left]`
/// that reaches furthest right. For each `i >= 1`:
///
/// 1. If `i < right`, position `i` sits inside that box, so it mirrors
///    position `i - left` of the prefix: start from
///    `z[i] = min(right - i, z[i - left])` instead of 0.
/// 2. Extend `z[i]` by direct comparison while characters match.
/// 3. If the match ends beyond `right`, it becomes the new box.
///
/// `right` only moves forward and each extension moves it, so the total is
/// O(n).
///
/// O(n) time and space.
///
/// ```
/// use dsa::algorithms::stringmatching::zalgorithm::z_array;
/// assert_eq!(z_array("aabxaab"), vec![7, 1, 0, 0, 3, 1, 0]);
/// ```
pub fn z_array(s: &str) -> Vec<usize> {
    z_of_bytes(s.as_bytes())
}

/// [`z_array`] on bytes, shared with [`z_search`] (which concatenates bytes).
fn z_of_bytes(s: &[u8]) -> Vec<usize> {
    let n = s.len();
    let mut z = vec![0; n];
    if n == 0 {
        return z;
    }
    z[0] = n;
    let (mut left, mut right) = (0, 0);
    for i in 1..n {
        if i < right {
            z[i] = (right - i).min(z[i - left]);
        }
        while i + z[i] < n && s[z[i]] == s[i + z[i]] {
            z[i] += 1;
        }
        if i + z[i] > right {
            left = i;
            right = i + z[i];
        }
    }
    z
}

/// Every start index (ascending, overlaps included) where `pattern` occurs
/// in `text`, via the Z-array of `pattern + text`.
///
/// A position `i >= m` of the concatenation with `z[i] >= m` starts a copy
/// of the whole pattern, so the text has a match at `i - m`. Only
/// `i <= n` (with `n = text.len()`) can start a full match.
///
/// There is **no separator** between pattern and text: the usual `'$'`
/// could occur in the text and fake a longer match. Without it a `z[i]`
/// may exceed `m` (the match runs on into the text), which is why the test
/// is `>= m` and not `== m`.
///
/// O(n + m) time and space.
///
/// # Errors
/// [`EmptyPattern`] if `pattern` is empty.
///
/// ```
/// use dsa::algorithms::stringmatching::zalgorithm::z_search;
/// assert_eq!(z_search("banana", "ana"), Ok(vec![1, 3]));
/// ```
pub fn z_search(text: &str, pattern: &str) -> Result<Vec<usize>, EmptyPattern> {
    if pattern.is_empty() {
        return Err(EmptyPattern);
    }
    let m = pattern.len();
    let combined: Vec<u8> = pattern.bytes().chain(text.bytes()).collect();
    let z = z_of_bytes(&combined);
    Ok((m..=text.len())
        .filter(|&i| z[i] >= m)
        .map(|i| i - m)
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn z_array_examples() {
        assert_eq!(z_array(""), Vec::<usize>::new());
        assert_eq!(z_array("a"), vec![1]);
        assert_eq!(z_array("aaaaa"), vec![5, 4, 3, 2, 1]);
        assert_eq!(z_array("abacaba"), vec![7, 0, 1, 0, 3, 0, 1]);
        assert_eq!(
            z_array("aabcaabxaaaz"),
            vec![12, 1, 0, 0, 3, 1, 0, 0, 2, 2, 1, 0]
        );
    }

    #[test]
    fn z_array_matches_brute_force() {
        let s = "abaababaabaababaababa";
        let b = s.as_bytes();
        let brute: Vec<usize> = (0..b.len())
            .map(|i| b[i..].iter().zip(b).take_while(|(x, y)| x == y).count())
            .collect();
        assert_eq!(z_array(s), brute);
    }

    #[test]
    fn search_examples() {
        assert_eq!(z_search("aaaaa", "aa"), Ok(vec![0, 1, 2, 3]));
        assert_eq!(z_search("aabaabaaab", "aabaa"), Ok(vec![0, 3]));
        assert_eq!(z_search("same", "same"), Ok(vec![0]));
    }

    #[test]
    fn no_separator_needed_even_with_dollar_signs() {
        assert_eq!(z_search("$a$a$", "a$"), Ok(vec![1, 3]));
    }

    #[test]
    fn edges() {
        assert_eq!(z_search("ab", "abc"), Ok(vec![]));
        assert_eq!(z_search("", "a"), Ok(vec![]));
        assert_eq!(z_search("abc", ""), Err(EmptyPattern));
    }
}
