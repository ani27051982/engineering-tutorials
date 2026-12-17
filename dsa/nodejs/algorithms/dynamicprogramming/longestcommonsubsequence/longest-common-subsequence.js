/**
 * Longest common subsequence (length), bottom-up dynamic programming.
 *
 * @module algorithms/dynamicprogramming/longestcommonsubsequence/longest-common-subsequence
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Length of the longest common subsequence of two strings.
 * `table[i][j]` = LCS of the first i chars of a and the first j chars of b.
 * Time O(|a| * |b|), space O(|a| * |b|) (one row would suffice; the full table is easier to read).
 * Strings are compared by UTF-16 code unit, like `a[i]`.
 * @param {string} a
 * @param {string} b
 * @returns {number}
 */
export function lcs(a, b) {
  const table = Array.from({ length: a.length + 1 }, () => new Array(b.length + 1).fill(0));
  for (let i = 1; i <= a.length; i += 1) {
    for (let j = 1; j <= b.length; j += 1) {
      table[i][j] = a[i - 1] === b[j - 1]
        ? table[i - 1][j - 1] + 1
        : Math.max(table[i - 1][j], table[i][j - 1]);
    }
  }
  return table[a.length][b.length];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link lcs}: classic string pairs, identical strings, no common character and
 * an empty string.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/longestcommonsubsequence/longest-common-subsequence.js`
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

  console.log('== Longest common subsequence ==');
  // A subsequence keeps order but may skip characters: "ACE" is in "ABCDE".
  run('lcs("ABCDE", "ACE")', () => lcs('ABCDE', 'ACE'));
  run('lcs("AGGTAB", "GXTXAYB") ("GTAB")', () => lcs('AGGTAB', 'GXTXAYB'));
  run('lcs("same", "same")', () => lcs('same', 'same'));
  run('lcs("abc", "xyz") (nothing in common)', () => lcs('abc', 'xyz'));
  run('lcs("abc", "ABC") (case-sensitive)', () => lcs('abc', 'ABC'));
  // There is no error path: every pair of strings has an LCS, possibly of length 0.
  run('edge case: lcs("", "abc")', () => lcs('', 'abc'));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
