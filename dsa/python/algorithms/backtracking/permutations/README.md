# Permutations (backtracking)

## What it is
Every ordering of a list. `[1, 2, 3]` has `3! = 6`:
`[1,2,3] [1,3,2] [2,1,3] [2,3,1] [3,1,2] [3,2,1]`.

```python
permutations(items: Sequence[int]) -> list[list[int]]
```

Equal values are **not** merged (`[1, 1, 2]` gives 6 lists). `[]` gives `[[]]`. No errors.

## How it works
1. Keep `current` (the arrangement being built) and `used[i]` (is position `i` taken?).
2. If `current` is full, record a copy.
3. Otherwise, for each position `i` in increasing order that is not used:
   mark it, append `items[i]`, recurse, then pop and unmark (backtrack).

Because positions are tried in index order, the output is in lexicographic order of the
**index** sequences. For `[3, 1, 2]` it starts `[3, 1, 2], [3, 2, 1], [1, 3, 2]`; the input
is not sorted first.

```
                    []
         /           |          \
       [1]          [2]         [3]
      /   \        /   \       /   \
  [1,2] [1,3]  [2,1] [2,3]  [3,1] [3,2]
    |     |      |     |      |     |
 [1,2,3] ...
```

## Complexity
O(n · n!) time (n! results, each copied in O(n)), O(n) extra space besides the output.

## When to use it
* Brute force over orderings for small n (n ≤ 10 is already 3.6 million): travelling
  salesman checks, assignment puzzles, testing.
* For distinct permutations of a multiset, sort first and skip a value equal to the
  previous one whose position is unused.
* In production code `itertools.permutations` does the same lazily (same order).

## Usage
```python
from algorithms.backtracking.permutations import permutations

assert permutations([1, 2, 3])[:3] == [[1, 2, 3], [1, 3, 2], [2, 1, 3]]
assert len(permutations([1, 1, 2])) == 6
assert permutations([]) == [[]]
```

## Common mistakes
* Swap-based generation (swap `i` with each later index): correct set, different order.
* Sorting the input first: changes the order the contract expects.
* Forgetting to unmark `used[i]` after the recursive call.
* Appending `current` itself instead of a copy.

## How to run
Run the demo in `main()` at the end of `permutations.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.backtracking.permutations.permutations
```

## Related lessons
[Subsets](../subsets/README.md), [n-queens](../nqueens/README.md).
