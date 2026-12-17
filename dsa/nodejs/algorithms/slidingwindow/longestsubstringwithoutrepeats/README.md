# Longest substring without repeating characters

Find the longest run of consecutive characters in which no character appears twice.

File: [`longest-substring-without-repeats.js`](longest-substring-without-repeats.js) ·
API: `longestSubstringWithoutRepeats(s)` → the substring (its length is `.length`)

## How it works
1. Keep a window `[start, i]` with all characters distinct, and a map `last[ch]` = the last
   index where `ch` was seen.
2. For each new character `s[i]`: if it was last seen **inside** the window
   (`last[ch] >= start`), move `start` to `last[ch] + 1`. A sighting before `start` is
   irrelevant; never move `start` backwards.
3. Record `last[ch] = i` and update the best window if this one is **strictly** longer
   (ties keep the leftmost window).

Example: `"abcabcbb"` → `"abc"`; `"pwwkew"` → `"wke"`; `"abba"` → `"ab"`.

## Complexity
| | time | space |
|---|---|---|
| sliding window + last-seen map | O(n) | O(min(n, alphabet)) |

Each index enters the window once and `start` only moves forward, so the scan is linear.

## When to use it
- Longest stretch of unique items: unique visitors in a session, distinct songs in a playlist run.
- The same template (grow right, jump/shrink left on violation) solves "longest substring with at
  most k distinct characters" and similar problems.

## Usage
```js
import { longestSubstringWithoutRepeats } from './longest-substring-without-repeats.js';

longestSubstringWithoutRepeats('abcabcbb');   // 'abc'
longestSubstringWithoutRepeats('pwwkew');     // 'wke'
longestSubstringWithoutRepeats('');           // ''
```

## Common mistakes
- `start = last[ch] + 1` without checking `last[ch] >= start`: on `"abba"` the window jumps
  *backwards* at the final `a` and reports `"bba"`.
- `>=` when comparing with the best length: returns a later window on ties (`"aab"` must give `"ab"`
  at index 1, `"pwwkew"` must give `"wke"`, not `"kew"`).
- Restarting the window from scratch at each repeat (O(n^2)).

## How to run
`longest-substring-without-repeats.js` ends with a small `main()` demo that prints each
step. It runs only when the file is executed directly; importing it (as the tests and
`index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats.js
```

## Related lessons
[minimumwindowsubstring](../minimumwindowsubstring/README.md), [maxsumsubarray](../maxsumsubarray/README.md).
