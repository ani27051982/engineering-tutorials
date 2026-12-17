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
