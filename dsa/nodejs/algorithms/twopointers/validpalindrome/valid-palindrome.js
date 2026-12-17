/**
 * Valid palindrome: pointers from both ends, skipping punctuation.
 *
 * @module algorithms/twopointers/validpalindrome/valid-palindrome
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {string} ch a single UTF-16 code unit
 * @returns {boolean} true for ASCII letters and digits only
 */
function isAsciiAlphanumeric(ch) {
  return /^[A-Za-z0-9]$/.test(ch);
}

/**
 * True if `text` reads the same both ways, considering only ASCII letters and
 * digits and ignoring case ("A man, a plan, a canal: Panama" → true).
 * Time O(n), space O(1).
 * @param {string} text
 * @returns {boolean}
 */
export function isPalindrome(text) {
  let i = 0;
  let j = text.length - 1;
  // Invariant: text[0..i-1] and text[j+1..] already mirror each other.
  while (i < j) {
    if (!isAsciiAlphanumeric(text[i])) {
      i += 1;
    } else if (!isAsciiAlphanumeric(text[j])) {
      j -= 1;
    } else {
      if (text[i].toLowerCase() !== text[j].toLowerCase()) return false;
      i += 1;
      j -= 1;
    }
  }
  return true;
}
