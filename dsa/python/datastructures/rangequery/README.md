# Range queries (`SegmentTree`, `FenwickTree`)

## What it is
Two structures that answer "sum (or min) of `a[l..r]`" and absorb "change `a[i]`"
both in O(log n). A plain array updates in O(1) but sums in O(n); a prefix-sum array
sums in O(1) but needs O(n) per update. When both happen often, use one of these.

* **Segment tree** (`segment_tree.py`): a binary tree over index ranges; supports range
  sum AND range minimum (any associative operation) with point assignment.
* **Fenwick tree / binary indexed tree** (`fenwick_tree.py`): one array and bit tricks;
  prefix sums, range sums and point add/assign. Smaller and faster, but only for
  invertible operations like `+` (no range minimum).

Ranges are **inclusive** `[l, r]` and 0-based; `l > r`, `l < 0` or `r >= n` is an `IndexError`.

## How it works
### Segment tree
1. The root covers `[0, n-1]`; a node covering `[lo, hi]` has children covering
   `[lo, mid]` and `[mid+1, hi]`, `mid = (lo + hi) // 2`; leaves cover one index.
2. Every node stores the sum and the min of its range. Nodes live in arrays: root at 1,
   children of `k` at `2k` and `2k+1`. **4n** slots suffice for any n (the tree is not
   complete when n is not a power of two).
3. **Query** `[l, r]` from the root: a node fully inside contributes its stored value, a
   node fully outside contributes nothing, others ask both children. At most 4 nodes per level.
4. **update(i, value)** is an **assignment**: rewrite the leaf, recompute its ancestors.

```
a = [5, 3, 8, 6]            sum 22 [0,3]
                           /            \
                  8 [0,1]                14 [2,3]
                  /    \                 /     \
              5 [0]   3 [1]          8 [2]    6 [3]
```

### Fenwick tree
1. Internally 1-based: `tree[p]` holds the sum of the `lowbit(p)` values ending at
   position `p`, where `lowbit(p) = p & -p` (`lowbit(12) = 4`: `tree[12]` covers positions 9..12).
2. `prefix_sum(i)` (inclusive, 0-based): start at `p = i + 1`, add `tree[p]`, strip the
   lowest bit (`p -= lowbit(p)`), repeat until 0.
3. `add(i, delta)`: start at `p = i + 1`, add `delta` to `tree[p]`, then `p += lowbit(p)`
   until past n (every range that covers `i`).
4. `range_sum(l, r) = prefix_sum(r) - prefix_sum(l - 1)`; `update(i, v)` is
   `add(i, v - a[i])` using a kept copy of the plain values.
5. Build in O(n): copy the values, then push each slot's total once into its parent
   range `p + lowbit(p)`.

## Complexity
| Operation | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| `range_sum` | O(log n) | O(log n) |
| `range_min` | O(log n) | not supported |
| `prefix_sum`, `add` | via `range_sum` / `update` | O(log n) |
| `update` (assign) | O(log n) | O(log n) |
| `get`, `size` | O(1) | O(1) |
| space | O(4n) | O(n) |

## API
| Method | Returns | Errors |
|---|---|---|
| `SegmentTree(values)`, `FenwickTree(values)` | tree (values may be empty) | |
| `range_sum(l, r)` | inclusive sum | `IndexError` for a bad range |
| `range_min(l, r)` (segment) | inclusive min | `IndexError` |
| `prefix_sum(i)` (Fenwick) | `a[0] + ... + a[i]` | `IndexError` |
| `add(i, delta)` (Fenwick) | `None`, `a[i] += delta` | `IndexError` |
| `update(i, value)` | `None`, `a[i] = value` | `IndexError` |
| `get(i)`, `size()`, `to_list()` | | `get`: `IndexError` |

## When to use it
* Many interleaved updates and range queries: leaderboards, frequency tables,
  inversion counting (Fenwick), range-min queries, sweep-line algorithms.
* Fenwick when sums are all you need; segment tree for min/max/gcd or lazy range updates.
* Not for static data: a prefix-sum array (sums) or a sparse table (min) answers in O(1).

## Usage
```python
from datastructures.rangequery import FenwickTree, SegmentTree

seg = SegmentTree([5, 3, 8, 6, 1])
fen = FenwickTree([5, 3, 8, 6, 1])
assert seg.range_sum(1, 3) == fen.range_sum(1, 3) == 17
assert seg.range_min(0, 4) == 1
seg.update(4, 10)
fen.update(4, 10)
assert seg.range_min(2, 4) == 6 and fen.prefix_sum(4) == 32
fen.add(0, -5)
assert fen.get(0) == 0
```

## Common mistakes
* Treating `update` as `+=` in the segment tree (only visible when an index is updated twice).
* An exclusive `prefix_sum` (off by one element) or mixing 0- and 1-based positions in Fenwick.
* Allocating `2n` segment-tree slots: always enough only when n is a power of two (n = 6
  already uses slot 13).
* Forgetting that any range on an empty tree is invalid.

## How to run
Run the demo in `main()` at the end of `segment_tree.py`; it prints each step of the lesson, the Fenwick tree included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.rangequery.segment_tree
```

## Related lessons
[array](../array/README.md), [heap](../heap/README.md) (another tree in an array),
[binarysearchtree](../binarysearchtree/README.md).
