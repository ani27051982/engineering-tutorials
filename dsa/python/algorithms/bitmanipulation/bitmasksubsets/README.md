# Subsets by bitmask

## What it is
All `2^n` subsets of a list, one for each integer `mask` from `0` to `2^n - 1`: bit `i`
of `mask` says whether `items[i]` is included.

`[1, 2, 3]` → `[], [1], [2], [1,2], [3], [1,3], [2,3], [1,2,3]`

```python
bitmask_subsets(items: Sequence[int]) -> list[list[int]]
```

Raises `ValueError` for more than 20 items (checked before generating anything).
Duplicates are not merged; elements keep index order.

## How it works
1. For `mask = 0, 1, ..., 2^n - 1` (`range(1 << n)`):
2. the subset is `[items[i] for i in range(n) if mask >> i & 1]`.

```
mask  bits (i = 2 1 0)  subset
0     0 0 0             []
1     0 0 1             [1]
2     0 1 0             [2]
3     0 1 1             [1, 2]
4     1 0 0             [3]
...
7     1 1 1             [1, 2, 3]
```

## Complexity
O(n · 2^n) time and output size, no recursion.

## When to use it
* Brute force over subsets for n ≤ 20: subset sum, set cover, small assignment problems.
* Bitmask DP (travelling salesman in O(2^n · n²)) indexes tables by exactly these masks.
* Enumerating the submasks of a mask: `sub = (sub - 1) & mask`.
* The [backtracking version](../../backtracking/subsets/README.md) gives the same subsets in
  pre-order and can prune.

## Usage
```python
from algorithms.bitmanipulation.bitmasksubsets import bitmask_subsets

assert bitmask_subsets([1, 2, 3]) == [[], [1], [2], [1, 2], [3], [1, 3], [2, 3], [1, 2, 3]]
assert bitmask_subsets([]) == [[]]
```

## Common mistakes
* Reading bit `n - 1 - i`: reverses which element each bit means.
* `range((1 << n) - 1)`: drops the full set.
* `1 << n` overflows a signed 32-bit integer from n = 31 on in fixed-width languages; the
  20-item cap keeps the output manageable anyway.

## How to run
Run the demo in `main()` at the end of `bitmask_subsets.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.bitmanipulation.bitmasksubsets.bitmask_subsets
```

## Related lessons
[Subsets (backtracking)](../../backtracking/subsets/README.md), [count set bits](../countsetbits/README.md).
