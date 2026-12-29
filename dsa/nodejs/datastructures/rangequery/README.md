# Range queries (`SegmentTree`, `FenwickTree`)

Given an array that keeps changing, answer "what is the sum (or minimum) of
`a[l..r]`?" quickly. Recomputing is O(n) per query; a prefix-sum array is O(1)
per query but O(n) per update. These two trees make BOTH O(log n).

| File | Class | Queries | Update |
|---|---|---|---|
| [`segment-tree.js`](segment-tree.js) | `SegmentTree` | range sum AND range min | assign `a[i] = v` |
| [`fenwick-tree.js`](fenwick-tree.js) | `FenwickTree` | prefix sum, range sum | add `a[i] += d`, or assign |
| [`range-checks.js`](range-checks.js) | (internal) | shared index/range validation | |

Ranges are **inclusive** `[l, r]` and 0-based. `l > r`, `l < 0` or `r >= n` is a
`RangeError`, and every range is bad on an empty array.

## Segment tree, step by step
```
a = [5, 2, 7, 1]               [0..3] sum 15 min 1
                              /                \
                     [0..1] 7, min 2       [2..3] 8, min 1
                      /      \               /      \
                    [0]5    [1]2           [2]7    [3]1
```
1. Each node covers a segment and stores its sum and min; children split it at `mid`.
   Stored in an array of size 4n: root at 1, children of `k` at `2k`, `2k + 1`.
2. **Query** `[l, r]` from the root: a node fully inside answers with its stored value, a
   node fully outside contributes nothing (0 for sum, +∞ for min), a partial overlap asks
   both children. O(log n) nodes are visited.
3. **update(i, v)** assigns the leaf, then recomputes each ancestor from its children.

## Fenwick tree, step by step
1. 1-based array `tree`; with `lowbit(i) = i & -i`, cell `tree[i]` holds the sum of the
   `lowbit(i)` elements ending at position `i` (`tree[6]` = a5 + a6, `tree[8]` = a1..a8).
2. **prefix(i)**: add `tree[i]`, then `i -= lowbit(i)`, until 0.
3. **add(i, d)**: add `d` to `tree[i]`, then `i += lowbit(i)`, until past n.
4. The public API is 0-based and inclusive: `prefixSum(i) = a[0] + ... + a[i]` uses position `i + 1`.
5. `rangeSum(l, r) = prefix(r) - prefix(l - 1)`; `update(i, v)` is `add(i, v - a[i])`,
   which is why a plain copy of the values is kept.

## Complexity

| Operation | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| range sum | O(log n) | O(log n) |
| range min | O(log n) | not supported |
| point update | O(log n) | O(log n) |
| `get`, `size` | O(1) | O(1) |
| Space | O(4n) | O(n) |

## When to use which
- **Fenwick**: sums (or anything invertible: XOR, counts) with point updates. Tiny and fast.
- **Segment tree**: any associative operation (min, max, gcd, sum), and it extends to
  range updates with lazy propagation. Min cannot be done by a Fenwick prefix trick because
  a minimum cannot be "subtracted".
- Neither is worth it for a static array: use a prefix-sum array (sums) or a sparse table (min).

## API

| Method | Returns | Errors |
|---|---|---|
| `new SegmentTree(values)`, `new FenwickTree(values)` | tree (input copied) | `RangeError` on non-integers |
| `SegmentTree#rangeSum(l, r)`, `rangeMin(l, r)` | number | `RangeError` on a bad range |
| `SegmentTree#update(i, v)` | `undefined` (assignment) | `RangeError` on a bad index |
| `FenwickTree#prefixSum(i)` | `a[0] + ... + a[i]` | `RangeError` |
| `FenwickTree#rangeSum(l, r)` | number | `RangeError` |
| `FenwickTree#add(i, d)`, `update(i, v)` | `undefined` | `RangeError` |
| `get(i)`, `size()`, `toList()` | number, number, copy | `get`: `RangeError` |

## Usage

```js
import { SegmentTree, FenwickTree } from './index.js';

const seg = new SegmentTree([5, 2, 7, 1]);
seg.rangeSum(1, 3);   // 10
seg.rangeMin(0, 2);   // 2
seg.update(3, 9);     // a = [5, 2, 7, 9]
seg.rangeMin(2, 3);   // 7

const fen = new FenwickTree([3, 1, 4, 1, 5]);
fen.prefixSum(2);     // 8 (3 + 1 + 4)
fen.add(0, 10);
fen.rangeSum(0, 1);   // 14
```

## Common mistakes
- **Update as increment**: `update` means assignment; doing `+=` double counts on a second update.
- **Exclusive prefix sums**: `prefixSum(i)` must include `a[i]` (1-based position `i + 1`).
- Sizing the segment tree array 2n: for n not a power of two the tree can need up to ~4n cells.
- A lowbit loop starting at index 0 never terminates (`0 & -0 === 0`): Fenwick is 1-based.

## How to run
`segment-tree.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.
The same demo also exercises `FenwickTree`.

```bash
cd dsa/nodejs
node datastructures/rangequery/segment-tree.js
```

## Related lessons
- [`../array`](../array/README.md): the plain array these trees index.
- [`../../algorithms/divideandconquer`](../../algorithms/divideandconquer/README.md): the split-in-half idea behind the segment tree.
- Integration test: `tests/integration/datastructures-rangequery-bruteforce.test.js`.
- Regression bugs: `tests/regression/datastructures-rangequery-bugs.test.js`.
