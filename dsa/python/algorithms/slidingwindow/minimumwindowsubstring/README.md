# Minimum window substring

## What it is
The shortest substring of `s` that contains every character of `t`, **counting
repeats** (`t = "aa"` needs two `a`). For `s = "ADOBECODEBANC"`, `t = "ABC"` it is
`"BANC"`. Leftmost among the shortest; `""` if none exists or `t` is empty.
Case-sensitive.

```python
minimum_window_substring(s: str, t: str) -> str
```

## How it works
1. `need` = character counts of `t`; `missing = len(t)`.
2. Move `right` across `s`. If `need[s[right]] > 0`, that character was still needed:
   `missing -= 1`. Always do `need[s[right]] -= 1` (negative means surplus).
3. While `missing == 0` the window `s[left : right+1]` covers `t`:
   * record it if strictly shorter than the best;
   * drop `s[left]`: `need[s[left]] += 1`; if it becomes positive, the window just lost a
     needed character, so `missing += 1`; `left += 1`.
4. Return the best window.

Expanding finds a valid window, shrinking makes it minimal for this `right`; every
minimal window is seen at some point.

## Complexity
O(|s| + |t|) time (each index enters and leaves the window once), O(alphabet) space.

## When to use it
* "Smallest range/window covering a set of requirements": search snippets, covering all
  item types, DNA motifs.
* The general shrinkable-window template: expand until valid, shrink while valid.

## Usage
```python
from algorithms.slidingwindow.minimumwindowsubstring import minimum_window_substring

assert minimum_window_substring("ADOBECODEBANC", "ABC") == "BANC"
assert minimum_window_substring("a", "aa") == ""
assert minimum_window_substring("aAbB", "ab") == "aAb"
```

## Common mistakes
* Using a set of `t`'s characters: ignores multiplicity (`("a", "aa")` must be `""`).
* Case folding: `"A"` and `"a"` are different characters.
* Counting `missing` down for surplus characters too, so the window looks valid too early.
* `<=` when comparing lengths: returns a later window on ties.

## How to run
Run the demo in `main()` at the end of `minimum_window_substring.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.slidingwindow.minimumwindowsubstring.minimum_window_substring
```

## Related lessons
[Longest substring without repeats](../longestsubstringwithoutrepeats/README.md),
[maximum sum window](../maxsumsubarray/README.md).
