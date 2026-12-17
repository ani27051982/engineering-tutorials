/**
 * The Z-algorithm: longest-common-prefix lengths of a string with each of its suffixes.
 *
 * @module algorithms/stringmatching/zalgorithm/z-algorithm
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The Z-array: `z[i]` = length of the longest common prefix of `s` and `s.slice(i)`.
 * By this definition `z[0] = s.length` (some texts write 0 there; this lesson does not).
 * `""` gives `[]`.
 *
 * Invariant: `[left, right)` is the matched window (a copy of a prefix of `s`) reaching furthest
 * right so far. For `i` inside it, `s[i..right)` equals `s[i-left..right-left)`, so `z[i]` is at
 * least `min(right - i, z[i - left])` for free; then extend by direct comparison. Every successful
 * comparison pushes `right` forward, so the total work is linear.
 *
 * Time O(n), space O(n).
 * @param {string} s
 * @returns {number[]}
 */
export function zArray(s) {
  const n = s.length;
  const z = new Array(n).fill(0);
  if (n > 0) z[0] = n;
  let left = 0;
  let right = 0;
  for (let i = 1; i < n; i += 1) {
    if (i < right) z[i] = Math.min(right - i, z[i - left]);
    while (i + z[i] < n && s[z[i]] === s[i + z[i]]) z[i] += 1;
    if (i + z[i] > right) {
      left = i;
      right = i + z[i];
    }
  }
  return z;
}

/**
 * Every start index (ascending) where `pattern` occurs in `text`, overlapping matches included.
 *
 * Build the Z-array of `pattern + text` WITHOUT a separator character (the text may contain any
 * ASCII, so no character is safe as a separator). Instead, only positions `i >= m` are read and
 * a match is `z[i] >= m`: the common prefix may run past `m`, but anything `>= m` means the whole
 * pattern matched at text index `i - m`.
 *
 * Time O(n + m), space O(n + m).
 * @param {string} text
 * @param {string} pattern non-empty
 * @returns {number[]}
 * @throws {RangeError} if `pattern` is empty
 */
export function zSearch(text, pattern) {
  if (pattern.length === 0) throw new RangeError('pattern must not be empty');
  const m = pattern.length;
  const n = text.length;
  const z = zArray(pattern + text);
  /** @type {number[]} */
  const out = [];
  for (let i = m; i <= n; i += 1) { // combined index i = text index i - m; last start is n - m
    if (z[i] >= m) out.push(i - m);
  }
  return out;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link zArray} and {@link zSearch}: the Z array of a small string, a search
 * through `pattern + separator + text`, overlapping matches and the error for an empty pattern.
 *
 * Run from `dsa/nodejs`: `node algorithms/stringmatching/zalgorithm/z-algorithm.js`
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

  console.log('== Z algorithm ==');
  // z[i] = length of the longest substring starting at i that is also a prefix of s.
  run('zArray("aabxaab")', () => zArray('aabxaab'));
  run('zArray("aaaaa")', () => zArray('aaaaa'));
  run('zSearch("baabaa", "aab")', () => zSearch('baabaa', 'aab'));
  run('zSearch("aaaa", "aa") (overlapping)', () => zSearch('aaaa', 'aa'));
  run('edge case: zArray("")', () => zArray(''));
  run('error: zSearch("abc", "")', () => zSearch('abc', ''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
