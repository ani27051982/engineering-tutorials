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
