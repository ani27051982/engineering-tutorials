/**
 * Naive (brute-force) string matching: try every alignment.
 *
 * @module algorithms/stringmatching/naive/naive-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Every start index (0-based, ascending) where `pattern` occurs in `text`, overlapping
 * matches included. A pattern longer than the text gives `[]`.
 *
 * Try each alignment `i = 0 .. n - m` (inclusive: the pattern may end exactly at the end of the
 * text) and compare character by character, stopping at the first mismatch.
 *
 * Time O(n·m) worst case (e.g. text `aaaa...`, pattern `aa...ab`), O(n) typical on natural text;
 * space O(1) besides the result.
 * @param {string} text
 * @param {string} pattern non-empty
 * @returns {number[]}
 * @throws {RangeError} if `pattern` is empty (it would "match" everywhere, which is never meant)
 */
export function naiveSearch(text, pattern) {
  if (pattern.length === 0) throw new RangeError('pattern must not be empty');
  const n = text.length;
  const m = pattern.length;
  /** @type {number[]} */
  const out = [];
  for (let i = 0; i <= n - m; i += 1) {
    let j = 0;
    while (j < m && text[i + j] === pattern[j]) j += 1;
    if (j === m) out.push(i);
  }
  return out;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link naiveSearch}: every match position, overlapping matches, no match, a
 * pattern longer than the text and the error for an empty pattern.
 *
 * Run from `dsa/nodejs`: `node algorithms/stringmatching/naive/naive-search.js`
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

  console.log('== Naive string search ==');
  run('naiveSearch("abracadabra", "abra")', () => naiveSearch('abracadabra', 'abra'));
  // Every start position is tried, so overlapping matches are all reported.
  run('naiveSearch("aaaa", "aa") (overlapping)', () => naiveSearch('aaaa', 'aa'));
  run('naiveSearch("hello", "xyz") (no match)', () => naiveSearch('hello', 'xyz'));
  run('edge case: pattern longer than text', () => naiveSearch('ab', 'abc'));
  run('error: empty pattern', () => naiveSearch('abc', ''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
