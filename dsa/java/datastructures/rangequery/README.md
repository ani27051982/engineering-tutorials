# Range queries (`SegmentTree`, `FenwickTree`)

Both structures answer "sum of `a[l..r]`" on an array that keeps changing, in O(log n) per query
**and** per update. A plain array sums in O(n); a prefix-sum array sums in O(1) but needs O(n)
to rebuild after each change. Ranges are inclusive and 0-based: `[l, r]` with `0 ≤ l ≤ r < n`.

## Segment tree
A binary tree over the index range, stored in arrays: node 1 covers `[0, n-1]`; node `k`
covering `[lo, hi]` has children `2k` (`[lo, mid]`) and `2k+1` (`[mid+1, hi]`). Each node stores
the **sum and the minimum** of its segment (any associative operation works the same way).
1. **build**: recursively fill leaves, then each parent from its two children: O(n).
2. **query [l, r]**: a node inside the range answers for its whole segment; a node outside
   contributes nothing (0 for sums, +∞ for min); a partial overlap asks both children. At most
   ~4 nodes per level are touched: O(log n).
3. **update(i, v)** is an *assignment*: overwrite the leaf, recompute every ancestor.
Splitting at the midpoint works for any n (not only powers of two); 4n slots always suffice.

```
values [5, -2, 7, 0, 3]            node: [range] sum
                 [0,4] 13
             /             \
        [0,2] 10          [3,4] 3
        /      \           /    \
    [0,1] 3   [2] 7     [3] 0  [4] 3
     /   \
  [0] 5 [1] -2
```

## Fenwick tree (binary indexed tree)
One array `tree[1..n]` (1-based). With `lowbit(i) = i & -i`, `tree[i]` holds the sum of the
`lowbit(i)` values ending at position i.
1. **prefix(i)**: add `tree[i]`, jump `i -= lowbit(i)`, repeat: each jump clears a bit.
2. **add(i, delta)**: add to `tree[i]`, jump `i += lowbit(i)`, repeat: exactly the slots whose
   ranges contain i.
3. **rangeSum(l, r)** = `prefix(r) − prefix(l − 1)`; **update(i, v)** = `add(i, v − a[i])`, which
   is why a copy of the plain values is kept.
4. **build** in O(n): put each value in its slot, then let slot i add its total to slot
   `i + lowbit(i)`.
The public `prefixSum(i)` is **inclusive**: `a[0] + … + a[i]`.

## Complexity
| Operation | Segment tree | Fenwick tree |
|---|---|---|
| build | O(n) | O(n) |
| range sum | O(log n) | O(log n) |
| range min | O(log n) | not supported |
| point update / add | O(log n) | O(log n) |
| `get`, `size` | O(1) | O(1) |
| Space | O(4n) | O(n) |
Sums are `long`, so adding many `int`s cannot overflow. The delta inside `FenwickTree.update` is a
`long` too: going from -2·10⁹ to 2·10⁹ is a change of 4·10⁹, which an `int` would wrap, and every
later sum would be off by 2³² although `get(i)` still looked right.

## When to use which
- **Fenwick**: sums (or anything invertible, like XOR) with point updates; less code, less memory.
- **Segment tree**: min/max/gcd (not invertible), several aggregates at once, or extensions such
  as range updates with lazy propagation.
- Array never changes? Use a prefix-sum array (O(1) queries). Few queries? Just loop.

## API
| `SegmentTree` | `FenwickTree` |
|---|---|
| `new SegmentTree(int[] values)` | `new FenwickTree(int[] values)` |
| `rangeSum(l, r)`, `rangeMin(l, r)` | `prefixSum(i)`, `rangeSum(l, r)` |
| `update(i, value)` (assignment) | `add(i, delta)`, `update(i, value)` |
| `get(i)`, `size()`, `toList()` | `get(i)`, `size()`, `toList()` |
Bad indices or ranges (`l > r`, `l < 0`, `r ≥ n`, any range on an empty array) throw
`IndexOutOfBoundsException`. `add` throws `ArithmeticException`, and changes nothing, when the
element would leave the `int` range.

## Usage
```java
SegmentTree st = new SegmentTree(new int[] {5, -2, 7, 0, 3});
st.rangeSum(1, 3);       // 5
st.rangeMin(0, 4);       // -2
st.update(1, 10);        // a[1] = 10

FenwickTree ft = new FenwickTree(new int[] {5, -2, 7, 0, 3});
ft.prefixSum(2);         // 10 (inclusive)
ft.add(0, 1);            // a[0] = 6
ft.rangeSum(0, 1);       // 4
```

## Common mistakes
- Treating segment-tree `update` as "add" (repeating it changes the sum again).
- Off-by-one between 0-based public indices and the Fenwick tree's 1-based slots; exclusive
  instead of inclusive prefix sums.
- Allocating `2n` segment-tree slots for an n that is not a power of two (it can need up to 4n).
- `int` sums, or an `int` delta in `update`, that overflow (named regression test
  `fenwickUpdateDeltaNeeds64Bits`).

## How to run
`SegmentTree` has a `main` that demonstrates this lesson (it covers `FenwickTree` too) and prints
each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.rangequery.SegmentTree
# or, without make:
mvn -q compile && java -cp target/classes datastructures.rangequery.SegmentTree
```

## Related lessons
[array](../array/README.md), [binarysearch](../../algorithms/searching/binarysearch/README.md)
(both rely on halving), [bitmanipulation](../../algorithms/bitmanipulation/README.md) (`i & -i`).
