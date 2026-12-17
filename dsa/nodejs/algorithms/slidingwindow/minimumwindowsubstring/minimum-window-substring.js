/**
 * Minimum window substring: the shortest window of `s` containing every character of `t`.
 *
 * @module algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Shortest substring of `s` that contains every character of `t` **with multiplicity**
 * (`t = "aa"` needs two `a`s). Leftmost among the shortest; `""` if there is none or `t` is empty.
 * Case-sensitive.
 *
 * `need[ch]` = how many more `ch` the window still needs (negative = surplus) and `missing` =
 * total characters still needed. Expand `right` one step at a time; while the window is valid
 * (`missing === 0`), record it if strictly shorter, then shrink from the left, giving back
 * `s[left]`. Recording only on a strictly shorter window keeps the leftmost on ties.
 *
 * Time O(|s| + |t|): each index enters and leaves the window once. Space O(alphabet).
 * @param {string} s
 * @param {string} t
 * @returns {string}
 */
export function minimumWindowSubstring(s, t) {
  if (t.length === 0) return '';
  /** @type {Map<string, number>} */
  const need = new Map();
  for (const ch of t) need.set(ch, (need.get(ch) ?? 0) + 1);
  let missing = t.length;
  let left = 0;
  let bestStart = -1;
  let bestLength = Infinity;
  for (let right = 0; right < s.length; right += 1) {
    const ch = s[right];
    const count = need.get(ch) ?? 0;
    if (count > 0) missing -= 1; // this character was still needed
    need.set(ch, count - 1);
    while (missing === 0) {
      if (right - left + 1 < bestLength) {
        bestStart = left;
        bestLength = right - left + 1;
      }
      const out = s[left];
      const back = /** @type {number} */ (need.get(out)) + 1;
      need.set(out, back);
      if (back > 0) missing += 1; // giving it back broke the window
      left += 1;
    }
  }
  return bestStart < 0 ? '' : s.slice(bestStart, bestStart + bestLength);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link minimumWindowSubstring}: the classic example, multiplicity (`"aa"`),
 * no valid window and the empty pattern.
 *
 * Run from `dsa/nodejs`: `node algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring.js`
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

  console.log('== Minimum window substring ==');
  run('minimumWindowSubstring("ADOBECODEBANC", "ABC")', () => minimumWindowSubstring('ADOBECODEBANC', 'ABC'));
  // Multiplicity counts: "aa" needs two a's, so the window must hold both.
  run('minimumWindowSubstring("baacab", "aa")', () => minimumWindowSubstring('baacab', 'aa'));
  run('minimumWindowSubstring("a", "aa") (not enough a\'s)', () => minimumWindowSubstring('a', 'aa'));
  run('minimumWindowSubstring("abc", "B") (case-sensitive)', () => minimumWindowSubstring('abc', 'B'));
  // There is no error path: "no window" is the empty string, as is an empty pattern.
  run('edge case: empty pattern', () => minimumWindowSubstring('abc', ''));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
