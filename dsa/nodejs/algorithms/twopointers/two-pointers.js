/**
 * The two-pointer technique: two indices move through an array (usually from
 * both ends, or one slow and one fast) so that a problem that looks O(n^2)
 * is solved in a single O(n) pass.
 *
 * @module algorithms/twopointers/two-pointers
 */

/**
 * Finds indices `[i, j]` (i < j) of a sorted array whose values add up to `target`.
 * If the sum is too small, only moving `i` right can increase it; if too large,
 * only moving `j` left can decrease it. So no pair is ever skipped.
 * Time O(n), space O(1).
 * @param {readonly number[]} sorted ascending array
 * @param {number} target
 * @returns {number[]} `[i, j]`, or `[]` if no pair exists
 */
export function pairSum(sorted, target) {
  let i = 0;
  let j = sorted.length - 1;
  while (i < j) {
    const sum = sorted[i] + sorted[j];
    if (sum === target) return [i, j];
    if (sum < target) i += 1;
    else j -= 1;
  }
  return [];
}

/**
 * Returns a NEW array with consecutive duplicates of a sorted array removed.
 * `slow` marks the end of the unique prefix, `fast` scans ahead.
 * Time O(n), space O(n) for the result (the input is not touched).
 * @template T
 * @param {readonly T[]} sorted
 * @returns {T[]}
 */
export function removeDuplicates(sorted) {
  const unique = [];
  for (let fast = 0; fast < sorted.length; fast += 1) {
    if (fast === 0 || sorted[fast] !== sorted[fast - 1]) unique.push(sorted[fast]);
  }
  return unique;
}

/**
 * @param {string} ch a single UTF-16 code unit
 * @returns {boolean} true for ASCII letters and digits only
 */
function isAsciiAlphanumeric(ch) {
  return /^[A-Za-z0-9]$/.test(ch);
}

/**
 * True if `text` reads the same both ways, considering only ASCII letters and
 * digits and ignoring case ("A man, a plan, a canal: Panama" → true).
 * Time O(n), space O(1).
 * @param {string} text
 * @returns {boolean}
 */
export function isPalindrome(text) {
  let i = 0;
  let j = text.length - 1;
  while (i < j) {
    if (!isAsciiAlphanumeric(text[i])) {
      i += 1;
    } else if (!isAsciiAlphanumeric(text[j])) {
      j -= 1;
    } else {
      if (text[i].toLowerCase() !== text[j].toLowerCase()) return false;
      i += 1;
      j -= 1;
    }
  }
  return true;
}

/**
 * "Container with most water": max of `(j - i) * min(h[i], h[j])`.
 * Start with the widest container; the shorter wall limits the area, so moving
 * the TALLER wall inward can never help. Always move the shorter one.
 * Time O(n), space O(1).
 * @param {readonly number[]} heights non-negative numbers
 * @returns {number} 0 when fewer than two walls
 */
export function maxArea(heights) {
  let i = 0;
  let j = heights.length - 1;
  let best = 0;
  while (i < j) {
    best = Math.max(best, (j - i) * Math.min(heights[i], heights[j]));
    if (heights[i] < heights[j]) i += 1;
    else j -= 1;
  }
  return best;
}

/**
 * Merges two sorted arrays into one new sorted array (the heart of merge sort),
 * with one pointer per input. Ties take from `a` first, so the merge is stable.
 * Time O(n + m), space O(n + m).
 * @param {readonly number[]} a ascending
 * @param {readonly number[]} b ascending
 * @returns {number[]}
 */
export function mergeSortedArrays(a, b) {
  const out = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    if (a[i] <= b[j]) out.push(a[i++]);
    else out.push(b[j++]);
  }
  while (i < a.length) out.push(a[i++]);
  while (j < b.length) out.push(b[j++]);
  return out;
}
