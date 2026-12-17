//! # Manacher's algorithm
//!
//! The longest palindromic substring in O(n). Expanding around each of the
//! 2n - 1 centres is O(n²); Manacher reuses the mirror image of positions
//! inside the rightmost palindrome found so far, the same trick as the
//! Z-algorithm's Z-box.
//!
//! Author: Animesh Kumar Dubey

/// The longest palindromic substring of `s`, the **leftmost** one on ties;
/// `""` for `""`. Byte by byte (the strings in this course are ASCII).
///
/// 1. Work on `t = #a#b#…#` (a separator between and around the bytes), so
///    even-length palindromes (`"bb"`) also have a centre: a `#`. Checking
///    only odd lengths is the classic bug (`"cbbd"` must give `"bb"`).
/// 2. `p[i]` = radius of the longest palindrome of `t` centred at `i`. It
///    equals the length of the matching palindrome in `s`, which starts at
///    `(i - p[i]) / 2`.
/// 3. Keep `[center - p[center], right]`, the palindrome reaching furthest
///    right. Inside it, position `i` mirrors `2·center - i`, so start from
///    `p[i] = min(right - i, p[mirror])`, then expand directly.
/// 4. Pick the largest radius; on equal length the smallest start (a
///    left-to-right scan with a strict `>` would already do that, the
///    explicit rule documents it: `"babad"` gives `"bab"`, not `"aba"`).
///
/// The separator is never compared with a byte of `s`: `t` is stored as
/// `Option<u8>` with `None` for `#`, so any ASCII text works, `#` included.
///
/// O(n) time (`right` only moves forward), O(n) extra space.
///
/// ```
/// use dsa::algorithms::stringmatching::manacher::manacher;
/// assert_eq!(manacher("babad"), "bab");
/// assert_eq!(manacher("cbbd"), "bb");
/// ```
pub fn manacher(s: &str) -> &str {
    let bytes = s.as_bytes();
    if bytes.is_empty() {
        return "";
    }
    // t = [None, Some(b0), None, Some(b1), None, ...]: 2n + 1 entries.
    let mut t: Vec<Option<u8>> = Vec::with_capacity(2 * bytes.len() + 1);
    t.push(None);
    for &b in bytes {
        t.push(Some(b));
        t.push(None);
    }
    let mut p = vec![0usize; t.len()];
    let (mut center, mut right) = (0, 0);
    for i in 0..t.len() {
        if i < right {
            p[i] = (right - i).min(p[2 * center - i]);
        }
        while i > p[i] && i + p[i] + 1 < t.len() && t[i - p[i] - 1] == t[i + p[i] + 1] {
            p[i] += 1;
        }
        if i + p[i] > right {
            center = i;
            right = i + p[i];
        }
    }
    let (mut best_len, mut best_start) = (0, 0);
    for (i, &radius) in p.iter().enumerate() {
        let start = (i - radius) / 2;
        if radius > best_len || (radius == best_len && start < best_start) {
            best_len = radius;
            best_start = start;
        }
    }
    s.get(best_start..best_start + best_len).unwrap_or("")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_examples() {
        assert_eq!(manacher("babad"), "bab");
        assert_eq!(manacher("cbbd"), "bb");
        assert_eq!(manacher("forgeeksskeegfor"), "geeksskeeg");
    }

    #[test]
    fn empty_and_single() {
        assert_eq!(manacher(""), "");
        assert_eq!(manacher("z"), "z");
    }

    #[test]
    fn no_repeats_gives_first_character() {
        assert_eq!(manacher("abcde"), "a");
        assert_eq!(manacher("Aa"), "A");
    }

    #[test]
    fn whole_string_palindromes() {
        assert_eq!(manacher("aaaa"), "aaaa");
        assert_eq!(manacher("racecar"), "racecar");
    }

    #[test]
    fn hash_characters_in_the_text_are_fine() {
        assert_eq!(manacher("a#a"), "a#a");
        assert_eq!(manacher("x##"), "##");
    }

    #[test]
    fn matches_expand_around_centre() {
        fn brute(s: &str) -> &str {
            let b = s.as_bytes();
            let mut best = "";
            for i in 0..b.len() {
                for j in i..b.len() {
                    let w = &b[i..=j];
                    if w.iter().eq(w.iter().rev()) && w.len() > best.len() {
                        best = &s[i..=j];
                    }
                }
            }
            best
        }
        for s in [
            "abacdfgdcaba",
            "abaxyzzyxf",
            "aabbaaccaabbaa",
            "abcbabcbabcba",
        ] {
            assert_eq!(manacher(s), brute(s), "{s}");
        }
    }
}
