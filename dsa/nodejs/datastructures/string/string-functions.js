/**
 * Classic string exercises, each written as a single linear pass where
 * possible: reverse the words of a sentence, anagram check with a count table,
 * run-length encoding and decoding, and the longest common prefix.
 *
 * Strings are treated as sequences of UTF-16 code units, which is exactly one
 * unit per character for ASCII text (the lessons' scope).
 *
 * @module datastructures/string/string-functions
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Words of `s` in reverse order, joined by single spaces. A word is a maximal
 * run of characters other than the space `' '` (only `' '` separates; tabs are
 * part of a word). Leading, trailing and repeated spaces disappear:
 * `"  the sky  is blue "` gives `"blue is sky the"`.
 *
 * Splitting on `' '` yields empty strings between repeated spaces; filtering
 * them out is what collapses the gaps. O(n) time and space.
 *
 * @param {string} s
 * @returns {string}
 */
export function reverseWords(s) {
  return s
    .split(' ')
    .filter((word) => word.length > 0)
    .reverse()
    .join(' ');
}

/**
 * True if `a` and `b` contain the same characters the same number of times.
 * Case-sensitive, and spaces and punctuation count (`"Dormitory"` vs
 * `"dirty room"` is false). One count table: +1 for every character of `a`,
 * -1 for every character of `b`; an anagram leaves every count at zero.
 * O(n) time (sorting both strings would be O(n log n)), O(alphabet) space.
 *
 * @param {string} a
 * @param {string} b
 * @returns {boolean}
 */
export function isAnagram(a, b) {
  if (a.length !== b.length) return false; // cheap early exit
  /** @type {Map<string, number>} */
  const counts = new Map();
  for (const ch of a) counts.set(ch, (counts.get(ch) ?? 0) + 1);
  for (const ch of b) {
    const left = (counts.get(ch) ?? 0) - 1;
    if (left < 0) return false; // b has more of `ch` than a
    counts.set(ch, left);
  }
  return true; // equal lengths and no negative count: all counts are zero
}

/** @param {string} ch @returns {boolean} */
const isDigit = (ch) => ch >= '0' && ch <= '9';

/**
 * Run-length encoding: every run of equal characters becomes its decimal count
 * followed by the character, counts of 1 included:
 * `"aaabcc"` → `"3a1b2c"`, twelve `a`s → `"12a"`, `""` → `""`.
 * Writing the 1s keeps the format unambiguous and the decoder simple.
 * O(n).
 *
 * @param {string} s
 * @returns {string}
 * @throws {RangeError} if `s` contains a digit (the encoding could not be decoded:
 *   `"11"` would encode as `"21"`, which decodes to `"1"`)
 */
export function rleEncode(s) {
  for (const ch of s) if (isDigit(ch)) throw new RangeError(`cannot run-length encode a digit: ${JSON.stringify(s)}`);
  const parts = [];
  let i = 0;
  while (i < s.length) {
    let j = i;
    while (j < s.length && s[j] === s[i]) j += 1; // s[i..j-1] is one run
    parts.push(`${j - i}${s[i]}`);
    i = j;
  }
  return parts.join('');
}

/**
 * Inverse of {@link rleEncode}. Grammar: `([1-9][0-9]* <non-digit>)*`, so counts
 * may have several digits (`"12a"`) and adjacent runs of the same character are
 * fine (`"2a1a"` → `"aaa"`). O(output length).
 *
 * @param {string} s
 * @returns {string}
 * @throws {RangeError} on a missing count (`"a"`), a count of 0 or with a leading
 *   zero (`"0a"`, `"03a"`), or trailing digits with no character (`"3a2"`)
 */
export function rleDecode(s) {
  const parts = [];
  let i = 0;
  while (i < s.length) {
    if (!isDigit(s[i]) || s[i] === '0') {
      throw new RangeError(`expected a count starting with 1-9 at index ${i} of ${JSON.stringify(s)}`);
    }
    let j = i;
    while (j < s.length && isDigit(s[j])) j += 1; // s[i..j-1] is the whole count
    if (j === s.length) throw new RangeError(`count without a character at the end of ${JSON.stringify(s)}`);
    parts.push(s[j].repeat(Number(s.slice(i, j))));
    i = j + 1;
  }
  return parts.join('');
}

/**
 * Longest string that is a prefix of every element; `""` for an empty list.
 * Case-sensitive. Start with the first string and shorten it against each
 * other string; stop early once it is empty. O(total length).
 *
 * @param {ReadonlyArray<string>} strings
 * @returns {string}
 */
export function longestCommonPrefix(strings) {
  if (strings.length === 0) return '';
  let prefix = strings[0];
  for (let i = 1; i < strings.length && prefix.length > 0; i += 1) {
    const s = strings[i];
    let k = 0;
    while (k < prefix.length && k < s.length && prefix[k] === s[k]) k += 1;
    prefix = prefix.slice(0, k);
  }
  return prefix;
}
