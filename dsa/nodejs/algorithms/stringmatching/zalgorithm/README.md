# Z-algorithm

For every position `i` of a string, compute how long the string starting at `i` agrees with the
string's own beginning. With that one array, pattern search becomes a linear scan.

File: [`z-algorithm.js`](z-algorithm.js) · API: `zArray(s)` → `z`, `zSearch(text, pattern)` → start indices

## How it works

**Z-array.** `z[i]` = length of the longest common prefix of `s` and `s[i..]`. By definition
`z[0] = s.length`. For `"aabxaab"`: `[7, 1, 0, 0, 3, 1, 0]`.
1. Keep the window `[left, right)` furthest to the right that matches a prefix of `s`.
2. For `i < right`, the characters `s[i..right)` are a copy of `s[i-left..right-left)`, so start
   from `z[i] = min(right - i, z[i - left])` instead of 0.
3. Extend `z[i]` by comparing characters directly; if the match reaches past `right`, move the window.

**Search.** Compute the Z-array of `pattern + text`. A position `i >= m` with `z[i] >= m` means the
pattern occurs at text index `i - m`. Textbooks insert a separator (`pattern + "$" + text`) to cap
`z` at `m`; that breaks when `$` can appear in the text, so this lesson uses no separator and tests
`z[i] >= m` instead.

## Complexity
| step | time | space |
|---|---|---|
| Z-array | O(n) | O(n) |
| search | O(n + m) | O(n + m) |

## When to use it
- Linear-time pattern search that is often simpler to get right than KMP.
- String periodicity, counting distinct substrings, "longest prefix that is also a substring"
  questions; anything about matching a string against its own prefix.

## Usage
```js
import { zArray, zSearch } from './z-algorithm.js';

zArray('aabxaab');                            // [7, 1, 0, 0, 3, 1, 0]
zSearch('ABABDABACDABABCABAB', 'ABABCABAB');  // [10]
zSearch('a$b$a', '$');                        // [1, 3] (no separator to collide with)
```

## Common mistakes
- Setting `z[0] = 0` and then using it (here it is the full length).
- A `$` separator that also occurs in the text: matches leak across the boundary.
- Starting every `z[i]` from 0: correct but O(n^2).

## How to run
`z-algorithm.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/stringmatching/zalgorithm/z-algorithm.js
```

## Related lessons
[kmp](../kmp/README.md) (the prefix function carries the same information), [naive](../naive/README.md),
[manacher](../manacher/README.md).
