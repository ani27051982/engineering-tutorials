# Range queries: segment tree and Fenwick tree (Rust)

| Structure | File | Type | Queries | Update |
|---|---|---|---|---|
| Segment tree | [`segmenttree.rs`](segmenttree.rs) | `SegmentTree` | range sum, range minimum | point assignment |
| Fenwick tree (binary indexed tree) | [`fenwicktree.rs`](fenwicktree.rs) | `FenwickTree` | prefix sum, range sum | point add, point assignment |

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `rangequery`.

```bash
cd dsa/rust
cargo run --example rangequery    # or: make run EXAMPLE=rangequery
```

## What it is

Both answer "what is the sum of `a[l..=r]`?" in O(log n) **while the array keeps changing**. The
naive answers are each fast at only one thing: summing on demand is O(n) per query; a prefix-sum
array answers in O(1) but each update rewrites O(n) prefixes. These trees store partial sums over
well-chosen blocks, so a query combines O(log n) blocks and an update touches O(log n) blocks.

Ranges are **inclusive** `[l, r]`, 0-based. `l > r` or `r >= n` is an `InvalidRange` error (so every
range on an empty tree is), and a bad point index is `DsaError::IndexOutOfBounds`.

## How it works

### Segment tree

1. Lay a binary tree over the array in flat vectors, the way a heap is stored: node 1 covers
   `[0, n − 1]`; node `k` covering `[lo, hi]` has children `2k` (`[lo, mid]`) and `2k + 1`
   (`[mid + 1, hi]`), `mid = (lo + hi) / 2`. Leaves cover one element. `4n` slots always suffice.
2. Every node stores the sum and the minimum of its range, built bottom-up in O(n).
3. **Query** `[l, r]`: a node inside the query answers from its stored value; a node outside
   contributes nothing (0 for sums, +∞ for minimum); otherwise ask both children. At most a few
   nodes per level do real work.
4. **Update** `a[i] = value`: replace the leaf, then recompute every ancestor from its two
   children. It is an assignment, not an increment.

### Fenwick tree

1. A 1-based array where `tree[i]` holds the sum of the `lowbit(i)` elements ending at `i`, with
   `lowbit(i) = i & −i` (in Rust, `i & i.wrapping_neg()` on `usize`):

   ```text
   i       1    2      3    4        5    6      7    8
   covers  a1   a1..a2 a3   a1..a4   a5   a5..a6 a7   a1..a8
   ```

2. **Sum of the first i elements**: add `tree[i]`, strip the lowest bit (`i -= lowbit(i)`), repeat
   until 0: at most log2(n) steps.
3. **Add** `delta` at `i`: add to `tree[i]`, then `i += lowbit(i)` until past `n`.
4. **prefix_sum(i)** is inclusive of `i`; **range_sum(l, r)** = sum of the first `r + 1` minus sum of
   the first `l`. That subtraction is why a Fenwick tree cannot do range minimum.
5. A copy of the plain values makes `get` O(1) and turns assignment into `add(i, value − a[i])`.
   The O(n) build adds each entry into its parent `i + lowbit(i)` once.

## Complexity

| | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| query, update | O(log n) | O(log n) |
| `get`, `len` | O(1) | O(1) |
| space | 4n per stored aggregate | n + 1 |
| range minimum | yes | no |

## When to use it

Running totals over data that changes: leaderboards, order books, counting inversions, "how many
values ≤ x so far" with coordinate compression, 2D prefix sums (a Fenwick tree of Fenwick trees).
Use a Fenwick tree for sums and counts (less code, less memory); use a segment tree for anything
not invertible (min, max, gcd) or for range updates with lazy propagation. If the array never
changes, a plain prefix-sum array (or a sparse table for minimum) is simpler and O(1) per query.

## API

| Fixture name | Segment tree | Fenwick tree |
|---|---|---|
| `new(values)` | `SegmentTree::new(&[i64])` | `FenwickTree::new(&[i64])` |
| `range_sum(l, r)` | `Result<i64, InvalidRange>` | `Result<i64, InvalidRange>` |
| `range_min(l, r)` | `Result<i64, InvalidRange>` | |
| `prefix_sum(i)` | | `Result<i64, DsaError>`, inclusive |
| `update(i, v)` | assignment, `Result<(), DsaError>` | assignment, `Result<(), DsaError>` |
| `add(i, delta)` | | `Result<(), DsaError>` |
| `get(i)`, `to_vec()`, `size()`, `is_empty()` | `get`, `to_vec`, `len`, `is_empty` | same |

## Usage

```rust
use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
use dsa::datastructures::rangequery::segmenttree::SegmentTree;

let mut seg = SegmentTree::new(&[5, 2, 7, 1, 3]);
assert_eq!(seg.range_sum(1, 3), Ok(10));
assert_eq!(seg.range_min(0, 2), Ok(2));
seg.update(3, 9)?; // a[3] = 9
assert_eq!(seg.range_min(1, 4), Ok(2));

let mut fen = FenwickTree::new(&[5, 2, 7, 1, 3]);
fen.add(0, 10)?; // a[0] += 10
assert_eq!(fen.prefix_sum(1), Ok(17)); // 15 + 2, inclusive
assert_eq!(fen.range_sum(2, 4), Ok(11));
```

## Common mistakes

* Adding the new value to the old one in a segment tree "update"
  (`segment_tree_update_is_assignment_not_increment`).
* An exclusive Fenwick prefix sum, or mixing the 0-based API with the 1-based array
  (`fenwick_prefix_sum_is_inclusive`).
* Sizing the segment tree `2n`: it can overflow for lengths that are not a power of two
  (`range_query_non_power_of_two_length`).
* Using a Fenwick tree for range minimum: subtraction does not undo a minimum.
* Looping `while i > 0` with a signed `lowbit` in a language where `-i` overflows; `usize` needs
  `wrapping_neg`.

## Related lessons

[Heap](../heap/README.md) (the same array-as-tree indexing),
[array](../array/README.md), [binary tree](../binarytree/README.md),
[sliding window](../../algorithms/slidingwindow/README.md) (another way to answer range questions
when the window only moves forward).
