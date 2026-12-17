/**
 * Manacher's algorithm: the longest palindromic substring in linear time.
 *
 * @module algorithms/stringmatching/manacher/manacher
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The longest palindromic substring of `s`; the LEFTMOST one on ties; `""` for `""`.
 *
 * Work on `t = "#a#b#...#"` (a `#` between and around the characters) so even- and odd-length
 * palindromes both have a centre character in `t`. `p[i]` = radius of the palindrome centred at
 * `t[i]`; it equals that palindrome's length in `s`, which starts at `(i - p[i]) / 2`.
 *
 * Invariant: `[center - p[center], right]` with `right = center + p[center]` is the palindrome
 * reaching furthest right. For `i < right`, its mirror `2*center - i` has a known radius, and the
 * symmetry gives `p[i] >= min(right - i, p[mirror])` for free; then expand by comparison. Each
 * successful comparison moves `right`, so the total work is linear. (The `#` is only a position
 * marker: `t[j]` is compared by index, so `#` occurring in `s` is harmless.)
 *
 * Time O(n), space O(n).
 * @param {string} s
 * @returns {string}
 */
export function manacher(s) {
  if (s.length === 0) return '';
  const t = `#${s.split('').join('#')}#`;
  const p = new Array(t.length).fill(0);
  let center = 0;
  let right = 0;
  for (let i = 0; i < t.length; i += 1) {
    if (i < right) p[i] = Math.min(right - i, p[2 * center - i]);
    while (i - p[i] - 1 >= 0 && i + p[i] + 1 < t.length && t[i - p[i] - 1] === t[i + p[i] + 1]) p[i] += 1;
    if (i + p[i] > right) {
      center = i;
      right = i + p[i];
    }
  }
  let bestLength = 0;
  let bestStart = 0;
  for (let i = 0; i < t.length; i += 1) {
    const start = (i - p[i]) >> 1;
    if (p[i] > bestLength || (p[i] === bestLength && start < bestStart)) {
      bestLength = p[i];
      bestStart = start;
    }
  }
  return s.slice(bestStart, bestStart + bestLength);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link manacher}: odd and even palindromes, the leftmost on ties, a whole
 * palindrome and the empty string.
 *
 * Run from `dsa/nodejs`: `node algorithms/stringmatching/manacher/manacher.js`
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

  console.log("== Manacher's longest palindromic substring ==");
  run('manacher("babad") (odd length, leftmost on a tie)', () => manacher('babad'));
  // The "#" separators give even palindromes like "bb" a centre too.
  run('manacher("cbbd") (even length)', () => manacher('cbbd'));
  run('manacher("forgeeksskeegfor")', () => manacher('forgeeksskeegfor'));
  run('manacher("racecar") (the whole string)', () => manacher('racecar'));
  run('manacher("abc") (single characters only)', () => manacher('abc'));
  // There is no error path: every string is valid input.
  run('edge case: empty string', () => manacher(''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
