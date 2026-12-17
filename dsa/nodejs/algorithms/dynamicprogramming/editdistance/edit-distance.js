/**
 * Edit (Levenshtein) distance with two rolling rows.
 *
 * @module algorithms/dynamicprogramming/editdistance/edit-distance
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Minimum number of single-character inserts, deletes and substitutions (each cost 1)
 * that turn `a` into `b`. Case-sensitive; no transpositions.
 *
 * `dist[i][j]` = distance between the first `i` chars of `a` and the first `j` chars of `b`:
 * - `dist[i][0] = i` (delete everything), `dist[0][j] = j` (insert everything);
 * - `dist[i][j] = min(dist[i-1][j] + 1, dist[i][j-1] + 1, dist[i-1][j-1] + (a[i-1] === b[j-1] ? 0 : 1))`.
 * Row `i` only reads row `i - 1`, so two rows of length `|b| + 1` suffice.
 *
 * Time O(|a| * |b|), space O(|b|).
 * @param {string} a
 * @param {string} b
 * @returns {number}
 */
export function editDistance(a, b) {
  // Row 0: turning "" into b[0..j) takes j inserts.
  let prev = Array.from({ length: b.length + 1 }, (_, j) => j);
  for (let i = 1; i <= a.length; i += 1) {
    const cur = new Array(b.length + 1);
    cur[0] = i; // turning a[0..i) into "" takes i deletes
    for (let j = 1; j <= b.length; j += 1) {
      const substitution = prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1);
      cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, substitution);
    }
    prev = cur;
  }
  return prev[b.length];
}
