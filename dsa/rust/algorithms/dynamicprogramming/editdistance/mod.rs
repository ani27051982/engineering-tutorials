//! # Edit distance (Levenshtein distance)
//!
//! The fewest single-character edits (insert, delete, substitute, each
//! costing 1) that turn one string into another. Bottom-up DP over prefixes,
//! kept to two rows: O(|a|·|b|) time, O(|b|) space.
//!
//! Author: Animesh Kumar Dubey

/// Levenshtein distance between `a` and `b`: the minimum number of
/// insertions, deletions and substitutions (each cost 1, no
/// transpositions) that turn `a` into `b`. Comparison is byte by byte and
/// case-sensitive (`"A"` and `"a"` are distance 1).
///
/// `dist[i][j]` = distance between the first `i` bytes of `a` and the first
/// `j` bytes of `b`:
///
/// * `dist[0][j] = j` (insert `j` bytes) and `dist[i][0] = i` (delete `i`);
/// * if `a[i-1] == b[j-1]`: `dist[i][j] = dist[i-1][j-1]` (free match);
/// * otherwise `1 + min(dist[i-1][j]` (delete), `dist[i][j-1]` (insert),
///   `dist[i-1][j-1]` (substitute)`)`.
///
/// Row `i` only reads row `i - 1`, so two rows of length `|b| + 1` suffice.
///
/// O(|a|·|b|) time, O(|b|) extra space.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;
/// assert_eq!(edit_distance("kitten", "sitting"), 3);
/// assert_eq!(edit_distance("", "abc"), 3);
/// ```
pub fn edit_distance(a: &str, b: &str) -> usize {
    let (a, b) = (a.as_bytes(), b.as_bytes());
    // Row 0: turning "" into b[..j] takes j insertions. Forgetting this
    // initialisation is the classic bug (wrong answer when a is empty).
    let mut previous: Vec<usize> = (0..=b.len()).collect();
    let mut current = vec![0usize; b.len() + 1];
    for (i, &ca) in a.iter().enumerate() {
        // Column 0: turning a[..=i] into "" takes i + 1 deletions.
        current[0] = i + 1;
        for (j, &cb) in b.iter().enumerate() {
            current[j + 1] = if ca == cb {
                previous[j]
            } else {
                // A substitution costs 1, not "delete + insert" = 2.
                1 + previous[j].min(previous[j + 1]).min(current[j])
            };
        }
        std::mem::swap(&mut previous, &mut current);
    }
    previous[b.len()]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_examples() {
        assert_eq!(edit_distance("kitten", "sitting"), 3);
        assert_eq!(edit_distance("flaw", "lawn"), 2);
        assert_eq!(edit_distance("intention", "execution"), 5);
    }

    #[test]
    fn empty_strings() {
        assert_eq!(edit_distance("", ""), 0);
        assert_eq!(edit_distance("abc", ""), 3);
        assert_eq!(edit_distance("", "abcd"), 4);
    }

    #[test]
    fn identical_strings_cost_nothing() {
        assert_eq!(edit_distance("same", "same"), 0);
    }

    #[test]
    fn substitution_costs_one() {
        assert_eq!(edit_distance("a", "b"), 1);
    }

    #[test]
    fn case_sensitive() {
        assert_eq!(edit_distance("A", "a"), 1);
    }

    #[test]
    fn symmetric() {
        assert_eq!(
            edit_distance("sunday", "saturday"),
            edit_distance("saturday", "sunday")
        );
    }

    #[test]
    fn no_transpositions() {
        // Swapping two neighbours costs two substitutions here (Damerau would say 1).
        assert_eq!(edit_distance("ab", "ba"), 2);
    }
}
