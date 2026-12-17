# Longest substring without repeating characters (`LongestSubstringWithoutRepeats`)

Returns the longest substring whose characters are all different; if several are equally long,
the **leftmost**. Its length is simply `result.length()`. A **variable-size sliding window**.

## How it works
1. Keep the window `s[start..i]` repeat-free and a map `lastSeen[ch]` = last index of `ch`.
2. For each `i`: if `s[i]` was last seen at an index `>= start` (inside the window), move
   `start` to just after it. An older occurrence is already outside and must **not** move
   `start` backwards.
3. Record `lastSeen[s[i]] = i`; if the window is **strictly** longer than the best, remember it.

`"abba"`: at the second `b` start jumps to 2; at the last `a` its previous index 0 is outside the
window, so start stays 2. Answer `"ab"`.

## Complexity
| Time | Space |
|---|---|
| O(n) | O(alphabet) for the map |

## When to use it
- "Longest stretch with no repeats / at most k distinct / at most k changes": the same
  expand-right, move-left-when-invalid pattern.
- For ASCII-only text an `int[128]` array is faster than a hash map.

## Usage
```java
import algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats;

LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("abcabcbb"); // "abc"
LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("pwwkew");   // "wke"
LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("abba");     // "ab"
```
There are no error cases; `""` gives `""`. Comparison is case-sensitive (`"Aa"` → `"Aa"`).

## Common mistakes
- Moving `start` backwards to an old occurrence (`"abba"` would report length 3).
- Updating the best on `>=`, which returns a later window on ties (`"aab"` must give `"ab"` at 1, and
  `"pwwkew"` must give `"wke"`, not `"kew"`).
- Restarting the scan from `start` after a repeat, which is O(n²).

## How to run
`LongestSubstringWithoutRepeats` has a `main` that demonstrates this lesson and prints each step.
From the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats
# or, without make:
mvn -q compile && java -cp target/classes algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats
```

## Related lessons
- [minimumwindowsubstring](../minimumwindowsubstring/README.md): shrink while valid instead of
  while invalid.
- [hashtable](../../../datastructures/hashtable/README.md): the last-seen map.
