/**
 * Knuth-Morris-Pratt string matching with the prefix (failure) function.
 *
 * @module algorithms/stringmatching/kmp/kmp
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The prefix function: `pi[i]` = length of the longest PROPER prefix of `pattern[0..i]` that is
 * also a suffix of it. `pi[0] = 0`; `""` gives `[]`.
 *
 * `k` is the length of the current border. To extend to `i`, try `pattern[k]`; on a mismatch
 * fall back to the next shorter border `pi[k - 1]` (a border of a border is a border). `k` grows by
 * at most 1 per step and every fallback shrinks it, so the total work is linear.
 *
 * Time O(m), space O(m).
 * @param {string} pattern
 * @returns {number[]}
 */
export function prefixFunction(pattern) {
  const pi = new Array(pattern.length).fill(0);
  let k = 0;
  for (let i = 1; i < pattern.length; i += 1) {
    while (k > 0 && pattern[i] !== pattern[k]) k = pi[k - 1];
    if (pattern[i] === pattern[k]) k += 1;
    pi[i] = k;
  }
  return pi;
}

/**
 * Every start index (ascending) where `pattern` occurs in `text`, overlapping matches included.
 *
 * Scan the text once, keeping `k` = how many pattern characters currently match. On a mismatch,
 * instead of moving back in the text, fall back to `pi[k - 1]`: the longest prefix of the pattern
 * that is still known to match. After a full match, fall back to `pi[m - 1]` (not 0) so matches
 * that overlap this one are found.
 *
 * Time O(n + m), space O(m).
 * @param {string} text
 * @param {string} pattern non-empty
 * @returns {number[]}
 * @throws {RangeError} if `pattern` is empty
 */
export function kmpSearch(text, pattern) {
  if (pattern.length === 0) throw new RangeError('pattern must not be empty');
  const pi = prefixFunction(pattern);
  const m = pattern.length;
  /** @type {number[]} */
  const out = [];
  let k = 0;
  for (let i = 0; i < text.length; i += 1) {
    while (k > 0 && text[i] !== pattern[k]) k = pi[k - 1];
    if (text[i] === pattern[k]) k += 1;
    if (k === m) {
      out.push(i - m + 1);
      k = pi[k - 1]; // keep the longest border: the next match may overlap this one
    }
  }
  return out;
}
