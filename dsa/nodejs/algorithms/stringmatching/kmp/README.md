# Knuth-Morris-Pratt (KMP)

Find every occurrence of a pattern in linear time by never moving backwards in the text.

File: [`kmp.js`](kmp.js) · API: `prefixFunction(pattern)` → `pi`, `kmpSearch(text, pattern)` → start indices

## How it works

**Prefix function.** `pi[i]` is the length of the longest proper prefix of `pattern[0..i]` that
is also a suffix of it (a *border*). For `"aabaaab"`: `[0, 1, 0, 1, 2, 2, 3]`.
Built left to right: try to extend the current border `k` with `pattern[i]`; on a mismatch fall
back to `pi[k - 1]`, the next shorter border, until it extends or `k` is 0.

**Search.**
1. Walk the text once, with `k` = number of pattern characters matched so far.
2. On a mismatch, set `k = pi[k - 1]` and retry the same text character: the first `pi[k - 1]`
   characters of the pattern are already known to match, so nothing is re-read.
3. When `k` reaches `m`, report `i - m + 1` and set `k = pi[m - 1]`, so overlapping occurrences
   (`"aa"` in `"aaaa"`) are found.

## Complexity
| step | time | space |
|---|---|---|
| prefix function | O(m) | O(m) |
| search | O(n) | O(1) extra |

Linear because `k` rises by at most one per text character and each fallback lowers it.

## When to use it
- Guaranteed linear search regardless of input (no bad cases, no hashing).
- Streaming text: it never needs to look back.
- The prefix function alone answers "shortest period of a string" (`m - pi[m-1]`) and border questions.

## Usage
```js
import { prefixFunction, kmpSearch } from './kmp.js';

prefixFunction('aabaaab');                      // [0, 1, 0, 1, 2, 2, 3]
kmpSearch('ABABDABACDABABCABAB', 'ABABCABAB');  // [10]
kmpSearch('aaaa', 'aa');                        // [0, 1, 2]
```

## Common mistakes
- Resetting `k` to 0 after a match: misses overlapping matches.
- Mixing the textbook `pi[0] = -1` convention into this one (here `pi[0] = 0`).
- Using `if` instead of `while` for the fallback, so only one shorter border is tried.
- Allowing an empty pattern.

## How to run
`kmp.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/stringmatching/kmp/kmp.js
```

## Related lessons
[naive](../naive/README.md), [zalgorithm](../zalgorithm/README.md), [rabinkarp](../rabinkarp/README.md).
