"""A double-ended queue (deque) on a circular buffer.

It extends the circular-buffer ``Queue`` idea to both ends: ``head`` can move
*backwards* too. Pushing at the front decrements ``head`` with a **floored**
modulo, so ``head = 0`` wraps to ``capacity - 1``. (Python's ``%`` is already
floored; in C, Java, JavaScript or Go ``-1 % 4 == -1`` and you must write
``((h - 1) % cap + cap) % cap``.)

Element ``i`` (0-based from the front) lives at ``buf[(head + i) % capacity]``,
so the back element is at ``(head + size - 1) % capacity``.

Capacity starts at 4, doubles when a push finds the buffer full, and never
shrinks. Growing "unrolls" the ring: the elements are copied in logical order
into slots ``0..size-1`` and ``head`` becomes 0.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from typing import Generic, TypeVar

T = TypeVar("T")

#: Capacity of a brand-new deque. Small so that wrap-around shows up in tests.
INITIAL_CAPACITY = 4


class Deque(Generic[T]):
    """Double-ended queue on a growable circular buffer.

    Invariants:

    * ``0 <= size <= capacity`` and ``0 <= head < capacity``;
    * the i-th element from the front is ``buf[(head + i) % capacity]``;
    * slots outside the live range hold ``None`` (no stale references).

    Complexity: every operation O(1), except a push that grows (O(n),
    amortised O(1)) and ``to_list`` (O(n)).
    """

    def __init__(self) -> None:
        """Create an empty deque with capacity 4."""
        self._buffer: list[T | None] = [None] * INITIAL_CAPACITY
        self._head = 0
        self._count = 0

    def push_front(self, value: T) -> None:
        """Insert ``value`` before the front. Amortised O(1)."""
        if self._count == len(self._buffer):
            self._grow()
        # Floored modulo: (0 - 1) % 4 == 3 in Python. A truncating `%` would
        # give -1 here and write outside the ring.
        self._head = (self._head - 1) % len(self._buffer)
        self._buffer[self._head] = value
        self._count += 1

    def push_back(self, value: T) -> None:
        """Append ``value`` after the back. Amortised O(1)."""
        if self._count == len(self._buffer):
            self._grow()
        self._buffer[(self._head + self._count) % len(self._buffer)] = value
        self._count += 1

    def pop_front(self) -> T:
        """Remove and return the front element. O(1).

        Raises:
            IndexError: if the deque is empty.
        """
        if self._count == 0:
            raise IndexError("pop_front from empty deque")
        value = self._buffer[self._head]
        self._buffer[self._head] = None
        self._head = (self._head + 1) % len(self._buffer)
        self._count -= 1
        return value  # type: ignore[return-value]

    def pop_back(self) -> T:
        """Remove and return the back element. O(1).

        The back lives at ``head + size - 1`` (not ``head + size``, which is the
        first FREE slot), taken modulo the capacity.

        Raises:
            IndexError: if the deque is empty.
        """
        if self._count == 0:
            raise IndexError("pop_back from empty deque")
        index = self._physical(self._count - 1)
        value = self._buffer[index]
        self._buffer[index] = None
        self._count -= 1
        return value  # type: ignore[return-value]

    def peek_front(self) -> T:
        """Return the front element without removing it. O(1).

        Raises:
            IndexError: if the deque is empty.
        """
        if self._count == 0:
            raise IndexError("peek_front at empty deque")
        return self._buffer[self._head]  # type: ignore[return-value]

    def peek_back(self) -> T:
        """Return the back element without removing it. O(1).

        Raises:
            IndexError: if the deque is empty.
        """
        if self._count == 0:
            raise IndexError("peek_back at empty deque")
        return self._buffer[self._physical(self._count - 1)]  # type: ignore[return-value]

    def get(self, index: int) -> T:
        """Return the ``index``-th element from the front. O(1).

        Raises:
            IndexError: unless ``0 <= index < size`` (no negative indexing).
        """
        if not 0 <= index < self._count:
            raise IndexError(f"index {index} out of range for size {self._count}")
        return self._buffer[self._physical(index)]  # type: ignore[return-value]

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return self._count

    def is_empty(self) -> bool:
        """Return ``True`` when the deque holds no elements. O(1)."""
        return self._count == 0

    def capacity(self) -> int:
        """Return the current buffer length (for teaching and tests). O(1)."""
        return len(self._buffer)

    def to_list(self) -> list[T]:
        """Return the elements front to back as a new list. O(n)."""
        return [self._buffer[self._physical(i)] for i in range(self._count)]  # type: ignore[misc]

    def __iter__(self) -> Iterator[T]:
        """Iterate front to back."""
        return iter(self.to_list())

    def __len__(self) -> int:
        """Support ``len(deque)``."""
        return self._count

    def __repr__(self) -> str:
        """Debug view, front to back."""
        return f"Deque(front->back={self.to_list()!r})"

    def _physical(self, logical: int) -> int:
        """Map a logical position (0 = front) to a buffer slot."""
        return (self._head + logical) % len(self._buffer)

    def _grow(self) -> None:
        """Double the buffer and unroll the ring so that ``head`` becomes 0. O(n).

        Copying the raw array would keep the wrapped layout in a bigger array,
        where ``(head + i) % capacity`` then points at empty slots.
        """
        old = self._buffer
        bigger: list[T | None] = [None] * (len(old) * 2)
        for i in range(self._count):
            bigger[i] = old[(self._head + i) % len(old)]
        self._buffer = bigger
        self._head = 0
