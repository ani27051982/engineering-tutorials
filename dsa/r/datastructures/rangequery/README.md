# Range queries: segment tree and Fenwick tree (R)

| Variant | File | Class |
|---|---|---|
| Segment tree (range sum, range min, point assignment) | [`segment_tree.R`](segment_tree.R) | `SegmentTree` |
| Fenwick tree / binary indexed tree (prefix sums, point add) | [`fenwick_tree.R`](fenwick_tree.R) | `FenwickTree` |
| Shared range check | [`range_check.R`](range_check.R) | `ds_range_check()` |

## Concept
Given an array that changes, answer "sum (or minimum) of `a[l..r]`" quickly.
A plain vector answers in O(n) per query; prefix sums answer in O(1) but
every update costs O(n). Both trees here do **both** in O(log n).

Ranges are **inclusive** `[l, r]` and 0-based, like the fixtures.

## How it works
**Segment tree.** A binary tree over the index range: the root covers
`[0, n-1]`, a node covering `[lo, hi]` has children covering `[lo, mid]` and
`[mid+1, hi]`, leaves are single elements, and every node stores the sum and
the minimum of its range. It is stored heap-style in arrays (node `k` has
children `2k` and `2k+1`; 4n slots always suffice, for any n, not only powers
of two).

```
values  5  2  8  1          [0,3] sum 16 min 1
                           /             \
                 [0,1] sum 7 min 2   [2,3] sum 9 min 1
                  /      \             /       \
                 5        2           8         1
```
* *query(l, r)*: from the root, a node fully inside `[l, r]` contributes its
  stored value, a disjoint node contributes the neutral element (0 for sum,
  `Inf` for min), anything else asks both children. At most about 4 nodes per
  level are touched: O(log n).
* *update(i, value)*: **assign** the leaf, then recompute the O(log n)
  ancestors from their children.

**Fenwick tree.** One array `tree[1..n]` (1-based inside) where `tree[i]`
holds the sum of the `lowbit(i)` elements ending at i, with
`lowbit(i) = i & -i`, the lowest set bit (`lowbit(12) = 4`).
* *prefix(i)*: add `tree[i]`, drop the lowest bit (`i - lowbit(i)`), repeat until 0.
* *add(i, d)*: add `d` to `tree[i]`, move to `i + lowbit(i)`, repeat while `≤ n`.
* `range_sum(l, r) = prefix(r) - prefix(l - 1)`; `update(i, v)` is `add(i, v - a[i])`
  using a kept copy of the plain values.
* Build in O(n): copy the values, then let each `tree[i]` add itself into
  `tree[i + lowbit(i)]`.

## Complexity
| Operation | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| range sum | O(log n) | O(log n) |
| range min | O(log n) | — (needs an invertible operation) |
| prefix sum | via range sum | O(log n) |
| point update / add | O(log n) | O(log n) |
| `get`, `size` | O(1) | O(1) |
| space | O(4n) | O(n) |

## When to use / when not
* Fenwick: prefix/range sums (or any invertible operation, like XOR) with
  point updates; tiny and fast.
* Segment tree: anything associative (min, max, gcd, sums), and extensions
  such as lazy propagation for range updates.
* If the array never changes, plain prefix sums (`cumsum()` in R) answer
  every range sum in O(1); for static range minimum use a sparse table.

## API
| Method | `SegmentTree` | `FenwickTree` |
|---|---|---|
| `$new(values)` | numeric vector or list, may be empty | same |
| `range_sum(l, r)` | sum; `tutorial_index_error` unless `0 <= l <= r < n` | same |
| `range_min(l, r)` | minimum | — |
| `prefix_sum(i)` | — | `a[0] + ... + a[i]`, i included |
| `add(i, delta)` | — | `a[i] += delta` |
| `update(i, value)` | `a[i] = value` | `a[i] = value` |
| `get(i)`, `size()`, `to_list()` | value, integer, numeric vector | same |

## Usage
```r
source("load_all.R")
st <- SegmentTree$new(c(5, 2, 8, 1))
st$range_sum(1, 3)    # 11
st$range_min(0, 2)    # 2
st$update(3, 10)      # assignment
st$range_min(1, 3)    # 2
ft <- FenwickTree$new(c(3, 2, -1, 6))
ft$prefix_sum(2)      # 4
ft$add(1, 10)
ft$range_sum(1, 3)    # 17
```

## Common mistakes
* Treating segment-tree `update` as "add" (updating the same index twice then doubles).
* An exclusive `prefix_sum(i)` (off by one element).
* Assuming n is a power of two; the tests use n = 7 and n = 11.
* Mixing 0-based public indexes with the Fenwick tree's 1-based internals.
* In R, writing one element of a vector held in an R6 field copies the whole
  vector; both classes detach the vector first (see `dynamic_array.R`).

## How to run
[`segment_tree.R`](segment_tree.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/rangequery/segment_tree.R
```

## Related lessons
* [Binary search tree](../binarysearchtree/README.md) and [heap](../heap/README.md)
  (the same array-as-tree layout).
* An integration test checks both trees against brute force on random updates.
