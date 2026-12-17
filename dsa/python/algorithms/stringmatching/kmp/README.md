# Knuth-Morris-Pratt (KMP)

## What it is
Linear-time string search. After a mismatch the naive search moves the text pointer
back; KMP never does. It precomputes, for every prefix of the pattern, how much of it
can be reused after a mismatch: the **prefix function**.

```python
prefix_function(pattern: str) -> list[int]
kmp_search(text: str, pattern: str) -> list[int]   # all starts, overlapping included
```

`kmp_search` raises `ValueError` for an empty pattern; `prefix_function("")` is `[]`.

## How it works

### Prefix function
`pi[i]` = length of the longest **proper** prefix of `pattern[:i+1]` that is also a
suffix of it (a "border"). `pi[0] = 0`.

```
pattern: a a b a a a b
pi:      0 1 0 1 2 2 3
```
Built left to right with `k` = current border length: while `pattern[i] != pattern[k]`,
fall back `k = pi[k - 1]` (the next shorter border); if they match, `k += 1`; `pi[i] = k`.

### Search
1. Walk the text once with `k` = number of pattern characters matched so far.
2. On a mismatch, fall back `k = pi[k - 1]` (keep the longest prefix that still matches)
   until the characters match or `k = 0`.
3. On a match `k += 1`. When `k == m`, report `i - m + 1` and set `k = pi[m - 1]`, so the
   next, overlapping match can reuse the border.

## Complexity
O(n + m) time: `k` increases at most once per text character, so the fall-backs are
paid for in total. O(m) space for `pi`.

## When to use it
* Guaranteed linear time on adversarial or repetitive input (DNA, logs).
* Streams: the text is read once, left to right, never revisited.
* The prefix function alone answers "shortest period of a string" (`m - pi[m-1]`) and
  "count prefix occurrences".

## Usage
```python
from algorithms.stringmatching.kmp import kmp_search, prefix_function

assert prefix_function("aabaaab") == [0, 1, 0, 1, 2, 2, 3]
assert kmp_search("ABABDABACDABABCABAB", "ABABCABAB") == [10]
assert kmp_search("aaaa", "aa") == [0, 1, 2]
```

## Common mistakes
* Resetting `k = 0` after a full match: overlapping matches are lost.
* Mixing in the `pi[0] = -1` convention from other textbooks (and returning it).
* Using `if` instead of `while` for the fall-back: only one border is tried.

## How to run
Run the demo in `main()` at the end of `kmp.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.stringmatching.kmp.kmp
```

## Related lessons
[Naive search](../naive/README.md), [Z-algorithm](../zalgorithm/README.md) (a different
linear-time view of the same information), [Rabin-Karp](../rabinkarp/README.md).
