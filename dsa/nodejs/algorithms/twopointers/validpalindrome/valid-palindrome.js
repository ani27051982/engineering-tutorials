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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link isPalindrome}: the Panama sentence, a near miss, digits, a string of
 * punctuation only and the empty string.
 *
 * Run from `dsa/nodejs`: `node algorithms/twopointers/validpalindrome/valid-palindrome.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Valid palindrome ==');
  // Pointers skip anything that is not an ASCII letter or digit, and compare case-insensitively.
  run('isPalindrome("A man, a plan, a canal: Panama")', () => isPalindrome('A man, a plan, a canal: Panama'));
  run('isPalindrome("race a car")', () => isPalindrome('race a car'));
  run('isPalindrome("12321")', () => isPalindrome('12321'));
  run('isPalindrome("0P") (digit vs letter)', () => isPalindrome('0P'));
  run('isPalindrome(".,!") (nothing left to compare)', () => isPalindrome('.,!'));
  // There is no error path: every string is valid input.
  run('edge case: empty string', () => isPalindrome(''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
