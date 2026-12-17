# Z-algorithm

## What it is
For a string `s`, `z[i]` is the length of the longest common prefix of `s` and the
suffix `s[i:]`. The Z-algorithm computes all of them in linear time, and pattern search
follows directly.

```python
z_array(s: str) -> list[int]
z_search(text: str, pattern: str) -> list[int]   # all starts, overlapping included
```

By this definition `z[0] = len(s)`; `z_array("")` is `[]`. `z_search` raises `ValueError`
for an empty pattern.

```
s:  a a b x a a b
z:  7 1 0 0 3 1 0
```

## How it works

### Z-array
Keep the **Z-box** `[left, right)`: the rightmost window found so far that equals a
prefix of `s`. For each `i >= 1`:
1. If `i < right`, the text `s[i:right]` is a copy of `s[i-left : right-left]`, so start
   from `z[i] = min(right - i, z[i - left])`.
2. Extend `z[i]` by direct comparison past what is known.
3. If `i + z[i] > right`, this becomes the new Z-box.

### Search
Compute `z` for `pattern + text`. Text index `i - m` starts a match exactly when
`z[i] >= m` for `i` in `m .. n`. Textbooks insert a separator (`pattern + "$" + text`);
that fails if `$` can occur in the text. Testing `>= m` needs no separator.

## Complexity
O(n) time for the array (each successful comparison moves `right` forward), O(n + m)
for the search. O(n + m) space.

## When to use it
* Pattern search when you find it easier to reason about than KMP (same power).
* Counting distinct substrings, string periods, and "which prefixes occur where".

## Usage
```python
from algorithms.stringmatching.zalgorithm import z_array, z_search

assert z_array("aabxaab") == [7, 1, 0, 0, 3, 1, 0]
assert z_search("a$b$a$b", "$b") == [1, 5]
```

## Common mistakes
* The `z[0] = 0` convention from some textbooks: the contract (and the definition) says `len(s)`.
* A separator character that can appear in the text.
* Forgetting the `min(right - i, ...)` cap: reuses information beyond what the Z-box proved.

## How to run
Run the demo in `main()` at the end of `z_algorithm.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.stringmatching.zalgorithm.z_algorithm
```

## Related lessons
[KMP](../kmp/README.md), [naive search](../naive/README.md), [Manacher](../manacher/README.md)
(the same "reuse a mirrored box" idea for palindromes).
