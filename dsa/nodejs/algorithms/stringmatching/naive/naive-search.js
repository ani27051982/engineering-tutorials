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
