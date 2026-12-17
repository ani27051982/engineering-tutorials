"""Segment tree: range sum and range minimum with point updates, both in O(log n).

A prefix-sum array answers range sums in O(1) but needs O(n) to absorb one
update; a plain array is the other way round. A segment tree gets both in
O(log n). It is a binary tree over the index range ``[0, n-1]``:

* the root covers ``[0, n-1]``; a node covering ``[lo, hi]`` has children
  covering ``[lo, mid]`` and ``[mid+1, hi]`` with ``mid = (lo + hi) // 2``;
* each leaf covers one index; each node stores the SUM and the MIN of its range.

Nodes live in arrays (root at 1, children of ``k`` at ``2k`` and ``2k+1``).
For any n, 4n slots are enough: the tree is not complete when n is not a power
of two, which is why the bound is 4n and not 2n.

A query ``[l, r]`` descends from the root: a node entirely inside the query
contributes its stored value, a node entirely outside contributes nothing,
anything else asks both children. At most four nodes per level are visited.

``update(i, value)`` is an ASSIGNMENT ``a[i] = value``: it rewrites the leaf
and recomputes its ancestors. (Adding ``value`` instead is a classic bug that
only shows when the same index is updated twice.)

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


class SegmentTree:
    """Range-sum and range-min segment tree over a list of integers.

    Ranges are inclusive ``[l, r]`` and 0-based; ``l > r``, ``l < 0`` or
    ``r >= n`` is an error (so any range on an empty tree is an error).

    Invariant: ``sums[k]``/``mins[k]`` are the sum/min of ``values[lo..hi]`` for
    the range ``[lo, hi]`` that node ``k`` covers.

    Complexity: build O(n); ``range_sum``, ``range_min``, ``update`` O(log n);
    ``get``, ``size`` O(1); ``to_list`` O(n); space O(4n).
    """

    def __init__(self, values: Sequence[int]) -> None:
        """Build the tree bottom-up over ``values`` (may be empty). O(n)."""
        self._values = list(values)  # plain copy: makes get/to_list O(1)/O(n)
        n = len(self._values)
        self._sums = [0] * (4 * max(n, 1))
        self._mins = [0] * (4 * max(n, 1))
        if n:
            self._build(1, 0, n - 1)

    def _build(self, node: int, lo: int, hi: int) -> None:
        """Fill node ``node`` covering ``[lo, hi]`` from its children. Recursion depth O(log n)."""
        if lo == hi:
            self._sums[node] = self._mins[node] = self._values[lo]
            return
        mid = (lo + hi) // 2
        self._build(2 * node, lo, mid)
        self._build(2 * node + 1, mid + 1, hi)
        self._pull(node)

    def _pull(self, node: int) -> None:
        """Recompute a node from its two children."""
        self._sums[node] = self._sums[2 * node] + self._sums[2 * node + 1]
        self._mins[node] = min(self._mins[2 * node], self._mins[2 * node + 1])

    def _check_range(self, left: int, right: int) -> None:
        """Raise ``IndexError`` unless ``0 <= left <= right < n``."""
        if not 0 <= left <= right < len(self._values):
            raise IndexError(f"bad range [{left}, {right}] for size {len(self._values)}")

    def _check_index(self, index: int) -> None:
        """Raise ``IndexError`` unless ``0 <= index < n``."""
        if not 0 <= index < len(self._values):
            raise IndexError(f"index {index} out of range for size {len(self._values)}")

    def range_sum(self, left: int, right: int) -> int:
        """Return ``a[left] + ... + a[right]`` (inclusive). O(log n).

        Raises:
            IndexError: for a bad range.
        """
        self._check_range(left, right)
        return self._query_sum(1, 0, len(self._values) - 1, left, right)

    def _query_sum(self, node: int, lo: int, hi: int, left: int, right: int) -> int:
        """Sum of ``[left, right]`` intersected with node ``node``'s range ``[lo, hi]``."""
        if right < lo or hi < left:
            return 0  # disjoint
        if left <= lo and hi <= right:
            return self._sums[node]  # fully covered
        mid = (lo + hi) // 2
        return self._query_sum(2 * node, lo, mid, left, right) + self._query_sum(
            2 * node + 1, mid + 1, hi, left, right
        )

    def range_min(self, left: int, right: int) -> int:
        """Return ``min(a[left..right])`` (inclusive). O(log n).

        Raises:
            IndexError: for a bad range.
        """
        self._check_range(left, right)
        return self._query_min(1, 0, len(self._values) - 1, left, right)

    def _query_min(self, node: int, lo: int, hi: int, left: int, right: int) -> int:
        """Min of ``[left, right]`` within node ``node``'s range (the caller guarantees overlap)."""
        if left <= lo and hi <= right:
            return self._mins[node]
        mid = (lo + hi) // 2
        if right <= mid:
            return self._query_min(2 * node, lo, mid, left, right)
        if left > mid:
            return self._query_min(2 * node + 1, mid + 1, hi, left, right)
        return min(
            self._query_min(2 * node, lo, mid, left, right),
            self._query_min(2 * node + 1, mid + 1, hi, left, right),
        )

    def update(self, index: int, value: int) -> None:
        """Assign ``a[index] = value`` and repair the path to the root. O(log n).

        Raises:
            IndexError: if ``index`` is out of range.
        """
        self._check_index(index)
        self._values[index] = value
        self._assign(1, 0, len(self._values) - 1, index, value)

    def _assign(self, node: int, lo: int, hi: int, index: int, value: int) -> None:
        """Descend to the leaf for ``index``, overwrite it, recompute on the way back."""
        if lo == hi:
            self._sums[node] = self._mins[node] = value
            return
        mid = (lo + hi) // 2
        if index <= mid:
            self._assign(2 * node, lo, mid, index, value)
        else:
            self._assign(2 * node + 1, mid + 1, hi, index, value)
        self._pull(node)

    def get(self, index: int) -> int:
        """Return ``a[index]``. O(1).

        Raises:
            IndexError: if ``index`` is out of range.
        """
        self._check_index(index)
        return self._values[index]

    def size(self) -> int:
        """Return ``n``. O(1)."""
        return len(self._values)

    def to_list(self) -> list[int]:
        """Return a copy of the current values. O(n)."""
        return list(self._values)

    def __len__(self) -> int:
        """Support ``len(tree)``."""
        return len(self._values)

    def __repr__(self) -> str:
        """Debug view: the current values."""
        return f"SegmentTree({self._values!r})"


def main() -> None:
    """Show range sums and minimums with point updates, then the Fenwick tree.

    Run from ``dsa/python``::

        python3 -m datastructures.rangequery.segment_tree
    """
    # Imported here so that importing this module never pulls in the variant.
    from datastructures.rangequery.fenwick_tree import FenwickTree

    values = [5, 2, 8, 1, 9, 3]
    print("== Segment tree ==")
    tree = SegmentTree(values)
    print(
        f"SegmentTree({values}) -> range_sum(1, 4) {tree.range_sum(1, 4)}, "
        f"range_min(1, 4) {tree.range_min(1, 4)}"
    )
    # An update touches only the O(log n) nodes on one root-to-leaf path.
    tree.update(3, 7)
    print(
        f"update(3, 7) -> {tree.to_list()}, range_sum(1, 4) {tree.range_sum(1, 4)}, "
        f"range_min(1, 4) {tree.range_min(1, 4)}"
    )
    print(f"range_sum(2, 2) -> {tree.range_sum(2, 2)} (a one-element range)")
    try:
        tree.range_sum(4, 1)
    except IndexError as error:
        print(f"range_sum(4, 1) -> error: {error}")

    print("== Fenwick tree ==")
    fenwick = FenwickTree(values)
    print(
        f"FenwickTree({values}) -> prefix_sum(3) {fenwick.prefix_sum(3)}, "
        f"range_sum(1, 4) {fenwick.range_sum(1, 4)}"
    )
    # add() applies a delta; update() assigns, by adding the difference.
    fenwick.add(0, 10)
    fenwick.update(3, 7)
    print(f"add(0, 10), update(3, 7) -> {fenwick.to_list()}, prefix_sum(3) {fenwick.prefix_sum(3)}")
    try:
        fenwick.get(6)
    except IndexError as error:
        print(f"get(6) -> error: {error}")


if __name__ == "__main__":
    main()
