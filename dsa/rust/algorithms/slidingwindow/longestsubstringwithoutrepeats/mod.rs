//! # Longest substring without repeating characters
//!
//! The longest run of distinct characters. A window `[start, i]` grows to
//! the right; when the new character already occurs inside it, `start`
//! jumps just past that earlier occurrence. Each index enters and leaves
//! once: O(n).
//!
//! Author: Animesh Kumar Dubey

/// The longest substring of `s` whose characters are all distinct, the
/// **leftmost** one on ties; `""` for `""`. Its length is `result.len()`.
/// Works on bytes (the strings in this course are ASCII).
///
/// Keep `last[byte]` = the index where each byte was last seen. For each
/// index `i`:
///
/// 1. If `s[i]` was last seen at `j >= start`, the window `[start, i]` holds
///    it twice: move `start` to `j + 1`. If `j < start` the old occurrence
///    is already outside the window; moving `start` back to `j + 1` would
///    re-admit a duplicate (`"abba"` must give `"ab"`).
/// 2. Record `last[s[i]] = i`.
/// 3. If the window is **strictly** longer than the best, remember it
///    (`>=` would return a later window on ties: `"pwwkew"` must give
///    `"wke"`, not `"kew"`).
///
/// A 256-entry array replaces a hash map because there are only 256 byte
/// values.
///
/// O(n) time, O(1) extra space (the 256-entry table).
///
/// ```
/// use dsa::algorithms::slidingwindow::longestsubstringwithoutrepeats::longest_substring_without_repeats;
/// assert_eq!(longest_substring_without_repeats("abcabcbb"), "abc");
/// assert_eq!(longest_substring_without_repeats("abba"), "ab");
/// ```
pub fn longest_substring_without_repeats(s: &str) -> &str {
    let bytes = s.as_bytes();
    let mut last: [Option<usize>; 256] = [None; 256];
    let (mut start, mut best_start, mut best_len) = (0, 0, 0);
    for (i, &b) in bytes.iter().enumerate() {
        if let Some(j) = last[usize::from(b)] {
            if j >= start {
                start = j + 1;
            }
        }
        last[usize::from(b)] = Some(i);
        if i + 1 - start > best_len {
            best_start = start;
            best_len = i + 1 - start;
        }
    }
    // Byte slicing is safe for ASCII; `get` keeps it panic-free for any
    // input (a window cut through a multi-byte character returns "").
    s.get(best_start..best_start + best_len).unwrap_or("")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_examples() {
        assert_eq!(longest_substring_without_repeats("abcabcbb"), "abc");
        assert_eq!(longest_substring_without_repeats("bbbbb"), "b");
        assert_eq!(longest_substring_without_repeats("pwwkew"), "wke");
    }

    #[test]
    fn empty_and_single() {
        assert_eq!(longest_substring_without_repeats(""), "");
        assert_eq!(longest_substring_without_repeats("x"), "x");
    }

    #[test]
    fn start_never_moves_backwards() {
        assert_eq!(longest_substring_without_repeats("abba"), "ab");
        assert_eq!(longest_substring_without_repeats("tmmzuxt"), "mzuxt");
    }

    #[test]
    fn leftmost_on_ties() {
        assert_eq!(longest_substring_without_repeats("aab"), "ab");
        assert_eq!(longest_substring_without_repeats("abcdab"), "abcd");
    }

    #[test]
    fn all_distinct_and_case_sensitive() {
        assert_eq!(longest_substring_without_repeats("aAbB"), "aAbB");
        assert_eq!(longest_substring_without_repeats("a b c"), "a b");
    }
}
