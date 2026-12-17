# Manacher's algorithm

Find the longest palindromic substring in O(n), where expanding around every centre takes O(n^2).

File: [`manacher.js`](manacher.js) · API: `manacher(s)` → the palindrome (leftmost on ties)

## How it works
1. Transform `"abba"` into `t = "#a#b#b#a#"`. Every palindrome in `s`, odd or even, now has a single
   centre character in `t`.
2. `p[i]` = radius of the longest palindrome in `t` centred at `i`. Conveniently, it equals the
   length of the corresponding palindrome in `s`, which starts at `(i - p[i]) / 2`.
3. Keep the palindrome `[center - p[center], right]` that reaches furthest right. For `i < right`
   the mirror position `2·center - i` has the same surroundings inside that palindrome, so start
   from `p[i] = min(right - i, p[mirror])` instead of 0.
4. Expand `p[i]` while the characters on both sides agree; if it passes `right`, update the centre.
5. Pick the largest `p[i]`; on equal length, the smallest start.

Example: `"babad"` → `"bab"` (not `"aba"`: leftmost wins), `"cbbd"` → `"bb"`.

## Complexity
| method | time | space |
|---|---|---|
| Manacher | O(n) | O(n) |
| expand around each centre | O(n^2) | O(1) |
| DP table | O(n^2) | O(n^2) |

## When to use it
- Longest palindromic substring, counting all palindromic substrings (sum of `(p[i] + 1) / 2`),
  palindrome queries on long strings.
- For short strings, expanding around each centre is simpler and fast enough.

## Usage
```js
import { manacher } from './manacher.js';

manacher('babad');   // 'bab'
manacher('cbbd');    // 'bb'
manacher('');        // ''
```

## Common mistakes
- Only odd-length centres: misses `"bb"` in `"cbbd"`.
- Keeping the rightmost palindrome on ties.
- Off-by-one when mapping back from `t` to `s` (the start is `(i - p[i]) / 2`).

## How to run
`manacher.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/stringmatching/manacher/manacher.js
```

## Related lessons
[zalgorithm](../zalgorithm/README.md) (the same "reuse the mirror" idea),
[validpalindrome](../../twopointers/validpalindrome/README.md).
