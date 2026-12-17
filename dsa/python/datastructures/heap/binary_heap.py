"""Array-backed binary heaps: ``MinHeap`` and ``MaxHeap``.

A binary heap is a complete binary tree stored level by level in a list:
the children of index ``i`` are ``2i + 1`` and ``2i + 2``, its parent is
``(i - 1) // 2``. No pointers are needed and the tree is always as short as
possible (height ``floor(log2 n) + 1``).

Heap property (min-heap): every parent is ``<=`` its children, so the minimum
is at index 0. A max-heap flips the comparison. Two repair moves keep it:

* **sift up** after appending at the end: swap with the parent while smaller;
* **sift down** after moving the last element to the root: swap with the
  SMALLER child while larger than it (swapping with the larger child would put
  the larger child above the smaller one and break the property).

``MinHeap`` and ``MaxHeap`` share all code; they differ only in
:meth:`_BinaryHeap._before`, the "should ``a`` sit above ``b``" test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable
from typing import Any, Generic, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...)."""

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


class _BinaryHeap(Generic[C]):
    """Shared implementation; subclasses decide the order with :meth:`_before`.

    Invariant: for every ``i > 0``, ``not _before(a[i], a[(i - 1) // 2])``
    (no child should sit above its parent).

    Complexity: ``push``/``pop`` O(log n), ``peek``/``size``/``is_empty`` O(1),
    ``heapify`` O(n), ``drain`` O(n log n).
    """

    def __init__(self, values: Iterable[C] = ()) -> None:
        """Create a heap, optionally built from ``values`` in O(n) (see :meth:`heapify`)."""
        self._items: list[C] = []
        self.heapify(values)

    def _before(self, a: C, b: C) -> bool:
        """Return ``True`` if ``a`` must sit strictly above ``b``."""
        raise NotImplementedError

    def push(self, value: C) -> None:
        """Add ``value``: append at the end, then sift it up. O(log n)."""
        self._items.append(value)
        self._sift_up(len(self._items) - 1)

    def pop(self) -> C:
        """Remove and return the top (min for ``MinHeap``, max for ``MaxHeap``). O(log n).

        The last element replaces the root and sifts down. When the heap holds a
        single element we just remove it: there is nothing left to sift.

        Raises:
            IndexError: if the heap is empty.
        """
        if not self._items:
            raise IndexError("pop from empty heap")
        last = self._items.pop()
        if not self._items:  # that was the only element
            return last
        top = self._items[0]
        self._items[0] = last
        self._sift_down(0)
        return top

    def peek(self) -> C:
        """Return the top without removing it. O(1).

        Raises:
            IndexError: if the heap is empty.
        """
        if not self._items:
            raise IndexError("peek at empty heap")
        return self._items[0]

    def heapify(self, values: Iterable[C]) -> None:
        """REPLACE the contents with ``values`` and restore the heap property bottom-up. O(n).

        Indices ``n // 2 .. n - 1`` are leaves (already heaps). Sifting down
        every inner node from ``n // 2 - 1`` back to 0 costs O(n) in total,
        because most nodes are near the bottom and sift only a little: cheaper
        than ``n`` pushes (O(n log n)).
        """
        self._items = list(values)
        for index in range(len(self._items) // 2 - 1, -1, -1):
            self._sift_down(index)

    def drain(self) -> list[C]:
        """Pop everything, returning the values in pop order (sorted). O(n log n)."""
        return [self.pop() for _ in range(len(self._items))]

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return len(self._items)

    def is_empty(self) -> bool:
        """Return ``True`` when the heap holds no elements. O(1)."""
        return not self._items

    def __len__(self) -> int:
        """Support ``len(heap)``."""
        return len(self._items)

    def __repr__(self) -> str:
        """Debug view of the internal array (level order, not sorted)."""
        return f"{type(self).__name__}({self._items!r})"

    def _sift_up(self, index: int) -> None:
        """Move ``items[index]`` up while it belongs above its parent. O(log n)."""
        items = self._items
        while index > 0:
            parent = (index - 1) // 2
            if not self._before(items[index], items[parent]):
                break
            items[index], items[parent] = items[parent], items[index]
            index = parent

    def _sift_down(self, index: int) -> None:
        """Move ``items[index]`` down, always swapping with the child that belongs higher. O(log n)."""
        items = self._items
        n = len(items)
        while True:
            best = index
            for child in (2 * index + 1, 2 * index + 2):
                if child < n and self._before(items[child], items[best]):
                    best = child
            if best == index:
                return
            items[index], items[best] = items[best], items[index]
            index = best


class MinHeap(_BinaryHeap[C]):
    """Binary min-heap: ``pop``/``peek`` return the smallest element.

    Complexity: ``push``/``pop`` O(log n), ``peek`` O(1), ``heapify`` O(n), ``drain`` O(n log n).
    """

    def _before(self, a: C, b: C) -> bool:
        """Smaller values sit higher."""
        return a < b


class MaxHeap(_BinaryHeap[C]):
    """Binary max-heap: ``pop``/``peek`` return the largest element.

    Complexity: ``push``/``pop`` O(log n), ``peek`` O(1), ``heapify`` O(n), ``drain`` O(n log n).
    """

    def _before(self, a: C, b: C) -> bool:
        """Larger values sit higher (written with ``<`` only, so any ``Comparable`` works)."""
        return b < a


def main() -> None:
    """Show the min-heap and max-heap, heapify, drain, and the stable priority queue.

    Run from ``dsa/python``::

        python3 -m datastructures.heap.binary_heap
    """
    # Imported here: priority_queue imports this module, so a top-level import would be circular.
    from datastructures.heap.priority_queue import PriorityQueue

    print("== Min-heap ==")
    low: MinHeap[int] = MinHeap()
    for value in (5, 3, 8, 1, 9, 2):
        low.push(value)
    # Only the root is guaranteed to be the minimum; the rest is "heap order", not sorted.
    print(f"push 5, 3, 8, 1, 9, 2 -> {low!r}, peek() -> {low.peek()}")
    print(f"pop() -> {low.pop()}, pop() -> {low.pop()}, size {low.size()}")
    print(f"drain() -> {low.drain()} (popping everything gives sorted order)")
    try:
        low.pop()
    except IndexError as error:
        print(f"pop() on empty heap -> error: {error}")

    print("== Max-heap ==")
    # heapify builds the heap bottom-up in O(n) instead of n pushes in O(n log n).
    high: MaxHeap[int] = MaxHeap([5, 3, 8, 1, 9, 2])
    print(f"MaxHeap([5, 3, 8, 1, 9, 2]) -> {high!r}, peek() -> {high.peek()}")
    print(f"drain() -> {high.drain()}")

    print("== Priority queue ==")
    tasks: PriorityQueue[str] = PriorityQueue()
    for priority, task in ((2, "write tests"), (1, "fix bug"), (2, "review PR"), (3, "lunch")):
        tasks.push(priority, task)
    print(f"push (2, write tests), (1, fix bug), (2, review PR), (3, lunch) -> size {tasks.size()}")
    print(f"peek() -> {tasks.peek()}")
    # Equal priorities come out in insertion order (FIFO), which a bare heap does not promise.
    print(f"drain() -> {tasks.drain()}")
    try:
        tasks.peek()
    except IndexError as error:
        print(f"peek() on empty queue -> error: {error}")


if __name__ == "__main__":
    main()
