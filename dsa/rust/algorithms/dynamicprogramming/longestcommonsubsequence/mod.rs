//! # Longest common subsequence (LCS)
//!
//! The longest sequence of characters that appears in both strings in the
//! same order, not necessarily adjacent ("ace" is a subsequence of
//! "abcde"). A 2-D table over prefixes: O(len(a) × len(b)) time and space.
//!
//! Author: Animesh Kumar Dubey

/// Length of the longest common subsequence of `a` and `b`. Compares
/// Unicode `char`s, not bytes.
///
/// `table[i][j]` is the LCS length of the first `i` chars of `a` and the
/// first `j` chars of `b`: on a match extend the diagonal, otherwise take
/// the better of dropping one char from either string.
/// O(len(a) × len(b)) time and space (two rows would suffice for the length).
///
/// ```
/// use dsa::algorithms::dynamicprogramming::longestcommonsubsequence::lcs;
/// assert_eq!(lcs("AGGTAB", "GXTXAYB"), 4); // "GTAB"
/// ```
pub fn lcs(a: &str, b: &str) -> usize {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let mut table = vec![vec![0usize; b.len() + 1]; a.len() + 1];
    for i in 1..=a.len() {
        for j in 1..=b.len() {
            table[i][j] = if a[i - 1] == b[j - 1] {
                table[i - 1][j - 1] + 1
            } else {
                table[i - 1][j].max(table[i][j - 1])
            };
        }
    }
    table[a.len()][b.len()]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_cases() {
        assert_eq!(lcs("abcde", "ace"), 3);
        assert_eq!(lcs("abc", "def"), 0);
        assert_eq!(lcs("same", "same"), 4);
    }

    #[test]
    fn empty_strings() {
        assert_eq!(lcs("", "abc"), 0);
        assert_eq!(lcs("abc", ""), 0);
        assert_eq!(lcs("", ""), 0);
    }

    #[test]
    fn compares_chars_not_bytes() {
        assert_eq!(lcs("héllo", "hello"), 4);
    }

    #[test]
    fn is_symmetric() {
        assert_eq!(lcs("AGGTAB", "GXTXAYB"), lcs("GXTXAYB", "AGGTAB"));
    }
}
