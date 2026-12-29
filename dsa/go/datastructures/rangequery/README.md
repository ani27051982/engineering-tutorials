# Range queries: segment tree and Fenwick tree (Go)

Package `tutorials/dsa/datastructures/rangequery`: `segment_tree.go`,
`fenwick_tree.go`, `rangequery.go` (package doc, errors, range checks).

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/rangequery/demo
```

## What it is

Both trees answer questions about a contiguous range of an integer array
while the array keeps changing:

| | range sum | range min | point update |
|---|---|---|---|
| plain array | O(n) | O(n) | O(1) |
| prefix-sum array | O(1) | no | O(n) |
| **segment tree** | O(log n) | O(log n) | O(log n) |
| **Fenwick tree** | O(log n) | no | O(log n) |

Ranges are **inclusive** `[l, r]` and 0-based; `l > r`, `l < 0` or `r >= n`
is `ErrInvalidRange` (so every range query on an empty tree fails).

## How it works

### Segment tree

A binary tree over index ranges: node 1 covers `[0, n-1]`, node `k`
covering `[lo, hi]` has children `2k` (`[lo, mid]`) and `2k+1`
(`[mid+1, hi]`). Each node stores the sum and the minimum of its range.

```
values [5, 2, 8, 1]               [0,3] sum 16 min 1
                                  /                \
                         [0,1] 7 / 2          [2,3] 9 / 1
                         /     \              /       \
                       [0]5   [1]2          [2]8     [3]1
```

* **Query** `[l, r]`: a node fully inside the range answers directly; a node
  partially inside asks its children. At most two nodes per level are
  partial, so O(log n).
* **Update** `a[i] = v` (an ASSIGNMENT): set the leaf, then recompute the
  sum and min of every ancestor.
* Arrays of 4n nodes are always enough (2n is guaranteed only
  for powers of two).

### Fenwick tree (binary indexed tree)

One array, 1-based: `tree[i]` holds the sum of the `lowbit(i)` values ending
at position `i`, where `lowbit(i) = i & -i` is the lowest set bit.

* **Prefix sum** of the first `i` values: add `tree[i]`, then
  `i -= lowbit(i)`, until 0. `PrefixSum(i)` is INCLUSIVE, so it reads the
  first `i + 1` values.
* **Add** `a[i] += d`: starting at `i + 1`, add `d` to `tree[j]`, then
  `j += lowbit(j)`, until past n.
* **Range sum** `[l, r]` = prefix(r + 1) - prefix(l).
* **Update** (assignment) is `Add(i, v - a[i])`, using a kept copy of the
  plain values.
* Built in O(n) by pushing each partial sum once to its parent
  `i + lowbit(i)`.

## Complexity

| Operation | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| `RangeSum` | O(log n) | O(log n) |
| `RangeMin` | O(log n) | n/a |
| `PrefixSum` | n/a | O(log n) |
| `Update` (assign) / `Add` | O(log n) | O(log n) |
| `Get`, `Size` | O(1) | O(1) |
| space | O(4n) | O(n) |

## When to use which

* **Fenwick**: sums (or any invertible operation, e.g. XOR) with point
  updates; tiny code, small memory, very fast.
* **Segment tree**: anything associative, including min/max/gcd, which
  cannot be "subtracted out" of a prefix; extends to lazy range updates.
* Neither for a static array: a prefix-sum array (sums) or a sparse table
  (min) answers in O(1).

## API

```go
var ErrIndexOutOfRange, ErrInvalidRange

func NewSegmentTree(values []int) *SegmentTree  // copies values
(t) RangeSum(l, r int) (int, error)
(t) RangeMin(l, r int) (int, error)
(t) Update(i, value int) error                  // a[i] = value
(t) Get(i int) (int, error)
(t) Size() int
(t) ToSlice() []int

func NewFenwickTree(values []int) *FenwickTree  // copies values
(f) PrefixSum(i int) (int, error)               // a[0] + ... + a[i]
(f) RangeSum(l, r int) (int, error)
(f) Add(i, delta int) error                     // a[i] += delta
(f) Update(i, value int) error                  // a[i] = value
(f) Get(i int) (int, error)
(f) Size() int
(f) ToSlice() []int
```

## Usage

```go
seg := rangequery.NewSegmentTree([]int{5, 2, 8, 1, 9, 3})
fen := rangequery.NewFenwickTree([]int{5, 2, 8, 1, 9, 3})
low, _ := seg.RangeMin(1, 4)   // 1
_ = fen.Add(3, 9)              // a[3] = 10
sum, _ := fen.RangeSum(1, 4)   // 2 + 8 + 10 + 9 = 29
fmt.Println(low, sum)
```

## Common mistakes

* **Update as increment**: the segment tree's `Update` assigns; adding the
  value instead only shows when the same index is updated twice.
* **Exclusive prefix sums**: `PrefixSum(i)` includes `a[i]`; with 1-based
  internals that is `prefix(i + 1)`.
* **Sizing the segment tree 2n**: works for powers of two, overflows for
  lengths like 6 or 11. Use 4n.
* **0-based Fenwick loops**: `lowbit(0) == 0`, so `j += lowbit(j)` never
  moves from 0. Keep the internals 1-based.
* **Exclusive vs inclusive range ends**: this lesson's `[l, r]` includes r.

## Related lessons

* `datastructures/array`: the plain array these trees accelerate.
* `algorithms/dynamicprogramming`: prefix sums are the simplest DP table.
* `algorithms/bitmanipulation`: `i & -i` and other low-bit tricks.
