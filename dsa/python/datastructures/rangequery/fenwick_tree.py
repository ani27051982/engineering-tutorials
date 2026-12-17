"""Fenwick tree (binary indexed tree): prefix sums with point updates in O(log n).

A Fenwick tree is a single array ``tree[1..n]`` (1-based on purpose) where
``tree[i]`` holds the sum of the ``lowbit(i)`` values ending at position ``i``,
with ``lowbit(i) = i & -i`` (the lowest set bit: ``lowbit(12) = 4``, so
``tree[12] = a[9] + a[10] + a[11] + a[12]`` in 1-based terms).

* prefix sum up to ``i``: add ``tree[i]``, strip the lowest bit
  (``i -= lowbit(i)``), repeat until 0; at most log2(n) steps.
* add ``delta`` at ``i``: add it to ``tree[i]``, then move to the next range
  that covers ``i`` (``i += lowbit(i)``), until past n.

It does less than a segment tree (sums, or any *invertible* operation; no
range minimum) but is shorter, uses n + 1 slots instead of 4n, and is very fast.

The public API is 0-based like the rest of the repo: index ``i`` maps to
internal position ``i + 1``. ``prefix_sum(i)`` is INCLUSIVE:
``a[0] + ... + a[i]``. A plain copy of the values is kept so that
``update`` (assignment) can be done as ``add(i, value - a[i])``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def lowbit(i: int) -> int:
    """Return the lowest set bit of ``i`` (``i & -i``): the length of the range ``tree[i]`` covers."""
    return i & -i


class FenwickTree:
    """Fenwick tree over a list of integers, with a 0-based public API.

    Invariant: ``tree[p] == sum(values[p - lowbit(p) .. p - 1])`` for ``1 <= p <= n``.

    Complexity: build O(n); ``prefix_sum``, ``range_sum``, ``add``, ``update`` O(log n);
    ``get``, ``size`` O(1); ``to_list`` O(n); space O(n).
    """

    def __init__(self, values: Sequence[int]) -> None:
        """Build in O(n): add each value to its own slot, then push it to its parent range once."""
        self._values = list(values)
        n = len(self._values)
        self._tree = [0] + self._values  # position p holds a[p-1] before propagation
        for p in range(1, n + 1):
            parent = p + lowbit(p)
            if parent <= n:
                self._tree[parent] += self._tree[p]

    def _check_index(self, index: int) -> None:
        """Raise ``IndexError`` unless ``0 <= index < n``."""
        if not 0 <= index < len(self._values):
            raise IndexError(f"index {index} out of range for size {len(self._values)}")

    def prefix_sum(self, index: int) -> int:
        """Return ``a[0] + ... + a[index]`` (INCLUSIVE). O(log n).

        Raises:
            IndexError: unless ``0 <= index < n``.
        """
        self._check_index(index)
        total = 0
        p = index + 1  # 0-based inclusive index -> 1-based position
        while p > 0:
            total += self._tree[p]
            p -= lowbit(p)
        return total

    def range_sum(self, left: int, right: int) -> int:
        """Return ``a[left] + ... + a[right]`` (inclusive) as a difference of two prefix sums. O(log n).

        Raises:
            IndexError: unless ``0 <= left <= right < n``.
        """
        if not 0 <= left <= right < len(self._values):
            raise IndexError(f"bad range [{left}, {right}] for size {len(self._values)}")
        before = self.prefix_sum(left - 1) if left > 0 else 0
        return self.prefix_sum(right) - before

    def add(self, index: int, delta: int) -> None:
        """Do ``a[index] += delta``. O(log n).

        Raises:
            IndexError: if ``index`` is out of range.
        """
        self._check_index(index)
        self._values[index] += delta
        p = index + 1
        while p < len(self._tree):
            self._tree[p] += delta
            p += lowbit(p)

    def update(self, index: int, value: int) -> None:
        """Assign ``a[index] = value``, done as ``add(index, value - a[index])``. O(log n).

        Raises:
            IndexError: if ``index`` is out of range.
        """
        self._check_index(index)
        self.add(index, value - self._values[index])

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
        return f"FenwickTree({self._values!r})"
