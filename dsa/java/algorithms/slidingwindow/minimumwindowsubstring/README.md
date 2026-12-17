# Minimum window substring (`MinimumWindowSubstring`)

The shortest substring of `s` that contains every character of `t` **with multiplicity**
(`t = "aab"` needs two `a`s and a `b`); the leftmost among the shortest; `""` if there is none
or `t` is empty. Case-sensitive.

## How it works
1. `need[ch]` = how many more `ch` the window still needs (negative means surplus), filled
   from `t`; `missing` = total characters still needed (starts at `|t|`).
2. Move `right` across `s`: if `need[s[right]] > 0` this character was useful, so `missing--`;
   then `need[s[right]]--`.
3. While `missing == 0` the window `s[left..right]` is valid: record it if it is **strictly**
   shorter than the best, then drop `s[left]`: `need[s[left]]++`, and if that becomes positive
   a required copy left the window, so `missing++`. Advance `left`.

## Complexity
| Time | Space |
|---|---|
| O(\|s\| + \|t\|) (each index enters and leaves the window once) | O(alphabet) |

## When to use it
- "Smallest range covering all required items": log windows containing all event types,
  shortest snippet containing all search terms.
- If order matters (t as a subsequence), this is a different problem (DP or two-pass scan).

## Usage
```java
import algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring;

MinimumWindowSubstring.minimumWindowSubstring("ADOBECODEBANC", "ABC"); // "BANC"
MinimumWindowSubstring.minimumWindowSubstring("a", "aa");              // "" (needs two a's)
MinimumWindowSubstring.minimumWindowSubstring("aAbB", "ab");           // "aAb"
```
There are no error cases.

## Common mistakes
- Ignoring multiplicity (a set of required characters instead of counts).
- Folding case.
- Recording on `<=`, which returns a later window on ties.
- Counting `missing--` for surplus copies (only while `need[ch] > 0`).

## How to run
`MinimumWindowSubstring` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring
# or, without make:
mvn -q compile && java -cp target/classes algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring
```

## Related lessons
- [longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md): the same window,
  maximising instead of minimising.
