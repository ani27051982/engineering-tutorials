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
