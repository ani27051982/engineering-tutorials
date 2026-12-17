# Longest substring without repeating characters

## What it is
The longest contiguous piece of a string in which no character appears twice. For
`"abcabcbb"` it is `"abc"` (length 3). On ties the **leftmost** one is returned.

```python
longest_substring_without_repeats(s: str) -> str   # the length is len(result)
```

`""` gives `""`. No errors. Case-sensitive.

## How it works
Keep a window `s[start : i+1]` with no repeats and a map `last[ch]` = last index of `ch`.
For each index `i`:
1. If `s[i]` was seen **inside** the window (`last[ch] >= start`), move `start` to
   `last[ch] + 1`, just past the earlier copy.
2. Record `last[ch] = i`.
3. If the window is strictly longer than the best so far, remember it.

The `last[ch] >= start` test matters: in `"abba"`, at the final `a` the earlier `a`
(index 0) is already outside the window `"b"`, and `start` must not jump back to 1.

## Complexity
O(n) time: `start` only moves forward, each step is O(1). O(min(n, alphabet)) space.

## When to use it
* The classic variable-size window: "longest window that satisfies a property that only
  breaks when a duplicate enters".
* Variants: at most k distinct characters, at most k repeats (use counts instead of last
  index and shrink with a loop).

## Usage
```python
from algorithms.slidingwindow.longestsubstringwithoutrepeats import longest_substring_without_repeats

assert longest_substring_without_repeats("abcabcbb") == "abc"
assert longest_substring_without_repeats("pwwkew") == "wke"
assert longest_substring_without_repeats("abba") == "ab"
```

## Common mistakes
* Moving `start` backwards to an occurrence that is already outside the window (`"abba"`
  then gives `"bba"`).
* `>=` when comparing lengths: returns a later window on ties (`"aab"` should give `"ab"`
  at index 1, and `"pwwkew"` `"wke"`, not `"kew"`).
* Restarting the scan from `last[ch] + 1` (O(n²) and easy to get wrong).

## How to run
Run the demo in `main()` at the end of `longest_substring_without_repeats.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.slidingwindow.longestsubstringwithoutrepeats.longest_substring_without_repeats
```

## Related lessons
[Minimum window substring](../minimumwindowsubstring/README.md),
[maximum sum window](../maxsumsubarray/README.md).
