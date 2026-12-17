//! # Valid palindrome
//!
//! Does a text read the same forwards and backwards, considering only
//! letters and digits and ignoring case? Compare from both ends inward.
//! O(n) time.
//!
//! Author: Animesh Kumar Dubey

/// `true` if `text` reads the same both ways, considering only ASCII letters
/// and digits and ignoring case. Every other character (spaces, punctuation,
/// non-ASCII) is skipped. The empty string is a palindrome. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::validpalindrome::is_palindrome;
/// assert!(is_palindrome("A man, a plan, a canal: Panama"));
/// assert!(!is_palindrome("race a car"));
/// ```
pub fn is_palindrome(text: &str) -> bool {
    // Bytes are safe here: every kept character is ASCII, a single byte.
    let kept: Vec<u8> = text
        .bytes()
        .filter(u8::is_ascii_alphanumeric)
        .map(|b| b.to_ascii_lowercase())
        .collect();
    if kept.is_empty() {
        return true;
    }
    let (mut left, mut right) = (0, kept.len() - 1);
    while left < right {
        if kept[left] != kept[right] {
            return false;
        }
        left += 1;
        right -= 1;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_and_blank_are_palindromes() {
        assert!(is_palindrome(""));
        assert!(is_palindrome(" "));
        assert!(is_palindrome(".,!"));
    }

    #[test]
    fn ignores_case_and_punctuation() {
        assert!(is_palindrome("No 'x' in Nixon"));
        assert!(!is_palindrome("ab"));
        assert!(is_palindrome("0P0"));
        assert!(!is_palindrome("0P"));
    }

    #[test]
    fn non_ascii_letters_are_ignored() {
        assert!(is_palindrome("été"));
    }
}
