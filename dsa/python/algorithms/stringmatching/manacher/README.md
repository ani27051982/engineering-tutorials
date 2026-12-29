# Manacher's algorithm (longest palindromic substring)

## What it is
The longest contiguous substring that reads the same forwards and backwards, in O(n).
On ties the **leftmost** one is returned: `"babad"` → `"bab"` (not `"aba"`), `"cbbd"` → `"bb"`.

```python
manacher(s: str) -> str
```

`""` gives `""`. No errors.

## How it works
1. Transform `s` into `t = "#a#b#a#"`. Every palindrome of `s`, odd or even length,
   now has exactly one centre in `t` (a letter or a `#`).
2. `p[i]` = radius of the longest palindrome in `t` centred at `i`. Conveniently, the
   radius equals the palindrome's length in `s`, and it starts at `(i - p[i]) // 2` in `s`.
3. Keep `center, right`: the palindrome reaching furthest right. For `i < right`, its mirror
   `2·center - i` lies inside the same big palindrome, so `p[i]` is at least
   `min(right - i, p[mirror])`. Only beyond `right` do characters need comparing.
4. Pick the largest radius; on a tie, the smallest start.

```
s = "cbbd"     t = # c # b # b # d #
               p = 0 1 0 1 2 1 0 1 0   -> radius 2 at the '#' between the b's: "bb"
```

## Complexity
O(n) time (`right` only moves forward, and every successful comparison moves it), O(n) space.
Expanding around each of the 2n−1 centres is the simpler O(n²) alternative.

## When to use it
* Longest palindromic substring, counting all palindromic substrings (`Σ (p[i] + 1) // 2`).
* For a handful of short strings the O(n²) centre expansion is fine and easier to read.
* Not for palindromic *subsequences*: that is a DP (LCS of `s` and `reversed(s)`).

## Usage
```python
from algorithms.stringmatching.manacher import manacher

assert manacher("babad") == "bab"
assert manacher("cbbd") == "bb"
assert manacher("forgeeksskeegfor") == "geeksskeeg"
```

## Common mistakes
* Only odd-length centres: `"cbbd"` then gives `"c"`.
* Picking the rightmost (or last-found) palindrome on ties.
* Sentinels `^`/`$` that can occur in the input; this version uses bounds checks.

## How to run
Run the demo in `main()` at the end of `manacher.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.stringmatching.manacher.manacher
```

## Related lessons
[Z-algorithm](../zalgorithm/README.md) (same mirrored-box reuse),
[valid palindrome](../../twopointers/validpalindrome/README.md).
