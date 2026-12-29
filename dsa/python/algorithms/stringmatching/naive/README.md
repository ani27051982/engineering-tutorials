# Naive string search

## What it is
Find every position where a pattern occurs in a text by trying each alignment and
comparing character by character. The baseline every other matcher is measured against.

```python
naive_search(text: str, pattern: str) -> list[int]
```

Returns all start indices, ascending, **overlapping matches included**
(`"aa"` in `"aaaa"` → `[0, 1, 2]`). A pattern longer than the text gives `[]`.
Raises `ValueError` for an empty pattern.

## How it works
1. For each alignment `i = 0, 1, ..., n - m` (that is `n - m + 1` alignments):
2. compare `text[i + j]` with `pattern[j]` for `j = 0, 1, ...`, stopping at the first mismatch;
3. if all `m` characters matched, record `i`.

```
text:    a b a b c
pattern: a b c        i = 0: mismatch at j = 2
           a b c      i = 1: mismatch at j = 0
             a b c    i = 2: match -> [2]
```

## Complexity
O(n · m) worst case (`"aaaa...a"` searched for `"aa...ab"`), O(n) typical when mismatches
come early. O(1) extra space besides the output.

## When to use it
* Short patterns and short texts: it has no preprocessing and great cache behaviour;
  `str.find` uses a tuned variant of this idea (since Python 3.10 it switches to the
  linear-time Two-Way algorithm for long inputs).
* As the reference to test faster algorithms against.
* Not for long, repetitive patterns or huge texts: use [KMP](../kmp/README.md) or
  [Z](../zalgorithm/README.md) (linear worst case).

## Usage
```python
from algorithms.stringmatching.naive import naive_search

assert naive_search("abababa", "aba") == [0, 2, 4]
assert naive_search("abc", "abcd") == []
```

## Common mistakes
* Loop bound `range(n - m)`: misses the last alignment (a pattern equal to the whole text
  is never found).
* Jumping `i += m` after a match: misses overlapping occurrences.
* Treating the empty pattern as matching everywhere instead of rejecting it.

## How to run
Run the demo in `main()` at the end of `naive_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.stringmatching.naive.naive_search
```

## Related lessons
[KMP](../kmp/README.md), [Rabin-Karp](../rabinkarp/README.md), [Z-algorithm](../zalgorithm/README.md).
