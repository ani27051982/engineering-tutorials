"""A growable array that manages its own fixed-size backing storage.

Python's built-in ``list`` already *is* a dynamic array. To make the idea
visible we pretend we only have fixed-size blocks of memory: the backing store
is a plain list that we allocate at a given length and never append to. When it
is full we allocate a bigger block and copy everything across.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from typing import Generic, TypeVar

T = TypeVar("T")

#: Capacity of a brand-new array. Small on purpose so growth is easy to observe.
INITIAL_CAPACITY = 4
#: Factor applied on growth. Doubling gives amortised O(1) appends.
GROWTH_FACTOR = 2


class DynamicArray(Generic[T]):
    """A resizable array with amortised O(1) ``push``.

    Invariants:

    * ``0 <= self._size <= len(self._slots)``
    * slots ``[0, size)`` hold the elements in order; slots ``[size, capacity)``
      are unused and hold ``None``.
    * capacity starts at 4, doubles when a write would overflow, never shrinks.

    Complexity: ``get``/``set``/``size``/``capacity`` O(1); ``push`` amortised
    O(1) (O(n) on the push that triggers a resize); ``insert``/``remove``/
    ``index_of`` O(n) because elements must shift or be scanned.
    """

    def __init__(self) -> None:
        """Create an empty array with capacity :data:`INITIAL_CAPACITY`."""
        self._slots: list[T | None] = [None] * INITIAL_CAPACITY
        self._size = 0

    # ------------------------------------------------------------------ queries
    def size(self) -> int:
        """Return the number of stored elements. O(1)."""
        return self._size

    def capacity(self) -> int:
        """Return how many elements fit before the next resize. O(1)."""
        return len(self._slots)

    def get(self, index: int) -> T:
        """Return the element at ``index``. O(1).

        Raises:
            IndexError: if ``index`` is not in ``[0, size)``. Negative indexes are
                rejected on purpose: this is not a Python list.
        """
        self._check_index(index, self._size)
        return self._slots[index]  # type: ignore[return-value]  # slot < size is filled

    def index_of(self, value: T) -> int:
        """Return the index of the first element equal to ``value``, or -1. O(n)."""
        for i in range(self._size):
            if self._slots[i] == value:
                return i
        return -1

    def to_list(self) -> list[T]:
        """Return a new Python list with the elements in order. O(n)."""
        return [self._slots[i] for i in range(self._size)]  # type: ignore[misc]

    # ---------------------------------------------------------------- mutators
    def push(self, value: T) -> None:
        """Append ``value`` at the end. Amortised O(1)."""
        self._ensure_room_for_one_more()
        self._slots[self._size] = value
        self._size += 1

    def set(self, index: int, value: T) -> None:
        """Replace the element at ``index``. O(1).

        Raises:
            IndexError: if ``index`` is not in ``[0, size)``.
        """
        self._check_index(index, self._size)
        self._slots[index] = value

    def insert(self, index: int, value: T) -> None:
        """Insert ``value`` before position ``index``; ``index == size`` appends. O(n).

        Raises:
            IndexError: if ``index`` is not in ``[0, size]`` (note the closed end).
        """
        self._check_index(index, self._size + 1)
        self._ensure_room_for_one_more()
        # Shift right, walking backwards so no element is overwritten before it moves.
        for i in range(self._size, index, -1):
            self._slots[i] = self._slots[i - 1]
        self._slots[index] = value
        self._size += 1

    def remove(self, index: int) -> T:
        """Remove and return the element at ``index``. O(n).

        Raises:
            IndexError: if ``index`` is not in ``[0, size)``.
        """
        self._check_index(index, self._size)
        removed = self._slots[index]
        for i in range(index, self._size - 1):
            self._slots[i] = self._slots[i + 1]
        self._size -= 1
        # Clear the freed slot so the array does not keep a stale reference alive.
        self._slots[self._size] = None
        return removed  # type: ignore[return-value]

    # ------------------------------------------------------------ dunder sugar
    def __len__(self) -> int:
        """Support ``len(arr)``."""
        return self._size

    def __iter__(self) -> Iterator[T]:
        """Iterate over the elements in order."""
        for i in range(self._size):
            yield self._slots[i]  # type: ignore[misc]

    def __repr__(self) -> str:
        """Debug view showing contents and capacity."""
        return f"DynamicArray({self.to_list()!r}, capacity={self.capacity()})"

    # ---------------------------------------------------------------- helpers
    @staticmethod
    def _check_index(index: int, upper_exclusive: int) -> None:
        if not 0 <= index < upper_exclusive:
            raise IndexError(f"index {index} out of range [0, {upper_exclusive})")

    def _ensure_room_for_one_more(self) -> None:
        """Grow (double) the backing store if it is full. O(n) when it grows."""
        if self._size < len(self._slots):
            return
        bigger: list[T | None] = [None] * (len(self._slots) * GROWTH_FACTOR)
        for i in range(self._size):
            bigger[i] = self._slots[i]
        self._slots = bigger


def main() -> None:
    """Show the dynamic array growing, shifting on insert/remove and rejecting bad indices.

    Run from ``dsa/python``::

        python3 -m datastructures.array.dynamic_array
    """
    print("== Dynamic array ==")
    array: DynamicArray[int] = DynamicArray()
    print(f"new array -> {array.to_list()} (size {array.size()}, capacity {array.capacity()})")
    # Capacity starts at 4, so the fifth push forces a grow-and-copy to 8.
    for value in (10, 20, 30, 40, 50):
        array.push(value)
    print(
        f"push 10, 20, 30, 40, 50 -> {array.to_list()} (size {array.size()}, capacity {array.capacity()})"
    )
    print(f"get(2) -> {array.get(2)}")
    array.set(0, 11)
    print(f"set(0, 11) -> {array.to_list()}")
    # insert and remove are O(n): every element after the index has to shift.
    array.insert(1, 15)
    print(f"insert(1, 15) -> {array.to_list()}")
    print(f"remove(3) -> {array.remove(3)}, now {array.to_list()}")
    print(f"index_of(40) -> {array.index_of(40)}, index_of(99) -> {array.index_of(99)}")
    # Edge case: insert at index == size is allowed and behaves like push.
    array.insert(array.size(), 60)
    print(f"insert(size, 60) -> {array.to_list()} (size {array.size()}, capacity {array.capacity()})")
    try:
        array.get(99)
    except IndexError as error:
        print(f"get(99) -> error: {error}")


if __name__ == "__main__":
    main()
