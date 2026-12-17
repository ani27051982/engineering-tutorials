/**
 * Longest substring without repeating characters (variable-size sliding window).
 *
 * @module algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The longest substring of `s` whose characters are all distinct; the LEFTMOST one on ties.
 * Its length is simply `result.length`.
 *
 * Window `s[start..i]` always has distinct characters (the invariant). `last` maps each
 * character to the index where it was last seen. When `s[i]` was seen inside the window
 * (`last >= start`), jump `start` just past that occurrence; if it was seen before the window,
 * leave `start` alone (moving it backwards would re-admit a repeat). The best window is replaced
 * only on a strictly longer one, which keeps the leftmost on ties.
 *
 * Time O(n), space O(min(n, alphabet)). Characters are compared as UTF-16 code units.
 * @param {string} s
 * @returns {string} `""` for an empty string
 */
export function longestSubstringWithoutRepeats(s) {
  /** @type {Map<string, number>} */
  const last = new Map();
  let start = 0;
  let bestStart = 0;
  let bestLength = 0;
  for (let i = 0; i < s.length; i += 1) {
    const seen = last.get(s[i]);
    if (seen !== undefined && seen >= start) start = seen + 1;
    last.set(s[i], i);
    if (i - start + 1 > bestLength) { // strict: an equal-length later window does not win
      bestStart = start;
      bestLength = i - start + 1;
    }
  }
  return s.slice(bestStart, bestStart + bestLength);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link longestSubstringWithoutRepeats}: the classic inputs, a string of one
 * repeated letter, a string with no repeats and the empty string.
 *
 * Run from `dsa/nodejs`: `node algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats.js`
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

  console.log('== Longest substring without repeating characters ==');
  // On a repeat, the left edge JUMPS past the previous copy instead of creeping one step at a time.
  for (const s of ['abcabcbb', 'pwwkew', 'abba', 'dvdf']) {
    run(`longestSubstringWithoutRepeats(${show(s)})`, () => longestSubstringWithoutRepeats(s));
  }
  run('longestSubstringWithoutRepeats("bbbbb")', () => longestSubstringWithoutRepeats('bbbbb'));
  run('longestSubstringWithoutRepeats("abcdef") (whole string)', () => longestSubstringWithoutRepeats('abcdef'));
  // There is no error path: every string is valid input.
  run('edge case: empty string', () => longestSubstringWithoutRepeats(''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
