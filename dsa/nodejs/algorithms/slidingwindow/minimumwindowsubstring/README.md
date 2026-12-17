# Minimum window substring

Given strings `s` and `t`, find the shortest substring of `s` that contains every character
of `t`, counting repeats (`t = "AAB"` needs two `A`s and a `B`).

File: [`minimum-window-substring.js`](minimum-window-substring.js) ·
API: `minimumWindowSubstring(s, t)` → the window, or `""`

## How it works
1. Count what is needed: `need[ch]` for each character of `t`, and `missing = t.length`.
2. Move `right` across `s`. Adding `s[right]`: if `need[ch] > 0` it was still needed, so
   `missing -= 1`; either way `need[ch] -= 1` (negative means surplus).
3. While `missing === 0` the window `[left, right]` is valid: record it if strictly shorter,
   then remove `s[left]` (`need[ch] += 1`; if that makes it positive, the window became invalid,
   `missing += 1`) and advance `left`.
4. Return the best window, `""` if the window never became valid.

Example: `s = "ADOBECODEBANC"`, `t = "ABC"` → `"BANC"`.

## Complexity
| | time | space |
|---|---|---|
| expand / shrink window | O(\|s\| + \|t\|) | O(alphabet) |

## When to use it
- Smallest span covering a set of required items: shortest log excerpt with all error codes,
  shortest passage containing all query words.
- The "expand until valid, shrink while valid" template fits any *minimum* window problem.

## Usage
```js
import { minimumWindowSubstring } from './minimum-window-substring.js';

minimumWindowSubstring('ADOBECODEBANC', 'ABC');   // 'BANC'
minimumWindowSubstring('a', 'aa');                // '' (needs two a's)
minimumWindowSubstring('aAbB', 'ab');             // 'aAb' (case-sensitive)
```

## Common mistakes
- Tracking a *set* of characters: ignores multiplicity, so `("a", "aa")` wrongly returns `"a"`.
- Lower-casing the strings: matching becomes case-insensitive.
- Recording on `<=`: returns a later window when two are equally short.
- Checking validity by comparing whole count maps each step (O(alphabet) per step).

## How to run
`minimum-window-substring.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring.js
```

## Related lessons
[longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md),
[maxsumsubarray](../maxsumsubarray/README.md).
