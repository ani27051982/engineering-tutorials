//! # Knuth-Morris-Pratt (KMP)
//!
//! After a partial match fails, the naive search slides the pattern by one
//! and re-reads text it has already seen. KMP precomputes, for every prefix
//! of the pattern, how much of it can be reused (the *prefix function*), so
//! the text is read exactly once: O(n + m).
//!
//! Author: Animesh Kumar Dubey

use super::EmptyPattern;

/// The KMP prefix (failure) function: `pi[i]` = length of the longest
/// **proper** prefix of `pattern[0..=i]` that is also a suffix of it.
/// `pi[0] = 0` (a proper prefix of one character is empty); `"" -> []`.
///
/// `k` = the current border length. For each `i >= 1`: while
/// `pattern[i] != pattern[k]` and `k > 0`, fall back to the next shorter
/// border, `k = pi[k - 1]`; if the characters match, `k += 1`; store
/// `pi[i] = k`. `k` grows by at most one per step and every fall-back
/// shrinks it, so the total work is O(m) (amortised).
///
/// Some textbooks shift the table so that `pi[0] = -1`; this one does not,
/// and no `-1` ever appears in the output.
///
/// O(m) time and space.
///
/// ```
/// use dsa::algorithms::stringmatching::kmp::prefix_function;
/// assert_eq!(prefix_function("ababaca"), vec![0, 0, 1, 2, 3, 0, 1]);
/// ```
pub fn prefix_function(pattern: &str) -> Vec<usize> {
    let p = pattern.as_bytes();
    let mut pi = vec![0; p.len()];
    let mut k = 0;
    for i in 1..p.len() {
        while k > 0 && p[i] != p[k] {
            k = pi[k - 1];
        }
        if p[i] == p[k] {
            k += 1;
        }
        pi[i] = k;
    }
    pi
}

/// Every start index (ascending, overlaps included) where `pattern` occurs
/// in `text`, found with the prefix function.
///
/// `k` = how many pattern characters currently match. For each text
/// character: fall back with `k = pi[k - 1]` while it mismatches, extend on
/// a match, and when `k == m` report `i + 1 - m` and set `k = pi[m - 1]`,
/// so the next match may overlap this one (resetting `k` to 0 would miss
/// `"aa"` at 1 in `"aaa"`).
///
/// O(n + m) time, O(m) extra space for the prefix function.
///
/// # Errors
/// [`EmptyPattern`] if `pattern` is empty.
///
/// ```
/// use dsa::algorithms::stringmatching::kmp::kmp_search;
/// assert_eq!(kmp_search("abababa", "aba"), Ok(vec![0, 2, 4]));
/// ```
pub fn kmp_search(text: &str, pattern: &str) -> Result<Vec<usize>, EmptyPattern> {
    if pattern.is_empty() {
        return Err(EmptyPattern);
    }
    let (t, p) = (text.as_bytes(), pattern.as_bytes());
    let pi = prefix_function(pattern);
    let mut matches = Vec::new();
    let mut k = 0;
    for (i, &ch) in t.iter().enumerate() {
        while k > 0 && ch != p[k] {
            k = pi[k - 1];
        }
        if ch == p[k] {
            k += 1;
        }
        if k == p.len() {
            matches.push(i + 1 - k);
            k = pi[k - 1]; // keep the longest border: overlaps are found
        }
    }
    Ok(matches)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prefix_function_examples() {
        assert_eq!(prefix_function(""), Vec::<usize>::new());
        assert_eq!(prefix_function("a"), vec![0]);
        assert_eq!(prefix_function("aaaa"), vec![0, 1, 2, 3]);
        assert_eq!(prefix_function("abcd"), vec![0, 0, 0, 0]);
        assert_eq!(prefix_function("aabaaab"), vec![0, 1, 0, 1, 2, 2, 3]);
    }

    #[test]
    fn classic_search() {
        assert_eq!(kmp_search("ABABDABACDABABCABAB", "ABABCABAB"), Ok(vec![10]));
    }

    #[test]
    fn overlapping_and_self_overlapping() {
        assert_eq!(kmp_search("aaaa", "aa"), Ok(vec![0, 1, 2]));
        assert_eq!(kmp_search("abababab", "abab"), Ok(vec![0, 2, 4]));
    }

    #[test]
    fn edge_cases() {
        assert_eq!(kmp_search("abc", "abc"), Ok(vec![0]));
        assert_eq!(kmp_search("ab", "abc"), Ok(vec![]));
        assert_eq!(kmp_search("", "a"), Ok(vec![]));
        assert_eq!(kmp_search("abc", ""), Err(EmptyPattern));
    }
}
