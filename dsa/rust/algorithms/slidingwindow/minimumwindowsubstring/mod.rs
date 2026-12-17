//! # Minimum window substring
//!
//! The shortest substring of `s` that contains every character of `t`,
//! counting repeats. A variable-size window: grow the right end until the
//! window is valid, then shrink the left end while it stays valid.
//! Each index enters and leaves once: O(|s| + |t|).
//!
//! Author: Animesh Kumar Dubey

/// The shortest substring of `s` containing every character of `t` **with
/// multiplicity** (`t = "aa"` needs two `a`s), the **leftmost** among the
/// shortest; `""` if there is none or `t` is empty. Case-sensitive, byte by
/// byte (the strings in this course are ASCII).
///
/// `need[b]` = how many more copies of byte `b` the window needs (negative
/// = surplus) and `missing` = the total still needed, initially `|t|`.
///
/// 1. Move `right` over `s`: if `need[s[right]] > 0` this byte fills a gap,
///    so `missing -= 1`; then `need[s[right]] -= 1`.
/// 2. While `missing == 0` the window is valid: record it if it is
///    **strictly** shorter than the best (keeps the leftmost on ties), then
///    drop `s[left]`: `need[s[left]] += 1`, and if that makes it positive a
///    required copy left the window, so `missing += 1`. Advance `left`.
///
/// O(|s| + |t|) time, O(1) extra space (two 256-entry tables).
///
/// ```
/// use dsa::algorithms::slidingwindow::minimumwindowsubstring::minimum_window_substring;
/// assert_eq!(minimum_window_substring("ADOBECODEBANC", "ABC"), "BANC");
/// assert_eq!(minimum_window_substring("a", "aa"), "");
/// ```
pub fn minimum_window_substring<'a>(s: &'a str, t: &str) -> &'a str {
    if t.is_empty() {
        return "";
    }
    let bytes = s.as_bytes();
    let mut need = [0i64; 256];
    for &b in t.as_bytes() {
        need[usize::from(b)] += 1;
    }
    let mut missing = t.len();
    let mut best: Option<(usize, usize)> = None; // (start, end) exclusive
    let mut left = 0;
    for (right, &b) in bytes.iter().enumerate() {
        if need[usize::from(b)] > 0 {
            missing -= 1;
        }
        need[usize::from(b)] -= 1;
        while missing == 0 {
            if best.is_none_or(|(start, end)| right + 1 - left < end - start) {
                best = Some((left, right + 1));
            }
            let out = usize::from(bytes[left]);
            need[out] += 1;
            if need[out] > 0 {
                missing += 1;
            }
            left += 1;
        }
    }
    best.and_then(|(start, end)| s.get(start..end))
        .unwrap_or("")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_example() {
        assert_eq!(minimum_window_substring("ADOBECODEBANC", "ABC"), "BANC");
    }

    #[test]
    fn empty_inputs() {
        assert_eq!(minimum_window_substring("abc", ""), "");
        assert_eq!(minimum_window_substring("", "a"), "");
        assert_eq!(minimum_window_substring("", ""), "");
    }

    #[test]
    fn multiplicity_counts() {
        assert_eq!(minimum_window_substring("a", "aa"), "");
        assert_eq!(minimum_window_substring("aa", "aa"), "aa");
        assert_eq!(minimum_window_substring("abaacbab", "aab"), "aba");
    }

    #[test]
    fn case_sensitive() {
        assert_eq!(minimum_window_substring("aAbB", "ab"), "aAb");
    }

    #[test]
    fn leftmost_of_the_shortest() {
        assert_eq!(minimum_window_substring("abcab", "ab"), "ab");
        assert_eq!(minimum_window_substring("bba", "ab"), "ba");
    }

    #[test]
    fn whole_string_and_no_match() {
        assert_eq!(minimum_window_substring("xyz", "zyx"), "xyz");
        assert_eq!(minimum_window_substring("xyz", "q"), "");
    }
}
