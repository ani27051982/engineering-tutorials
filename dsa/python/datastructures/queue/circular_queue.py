"""A FIFO queue backed by a circular buffer.

Why not ``list.pop(0)``? Removing from the front of a list shifts every other
element: O(n). A circular buffer instead moves a ``head`` index forward and lets
the tail *wrap around* to the start of the array, so both ends are O(1).

The tricky part is growing. When the buffer is full the live elements may be
split in two segments, ``[head, capacity)`` followed by ``[0, tail)``. Copying
the array as-is would keep that split in a bigger array where it no longer
makes sense. We "unroll" it: copy the elements in logical order into slots
``0..count-1`` of the new array and reset ``head`` to 0.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Generic, TypeVar

T = TypeVar("T")

#: Capacity of a brand-new queue. Small so that wrap-around shows up in tests.
INITIAL_CAPACITY = 4


class Queue(Generic[T]):
    """FIFO queue on a circular buffer.

    Invariants:

    * ``0 <= self._count <= len(self._buffer)``
    * the front element lives at ``self._buffer[self._head]``
    * the i-th element (0-based from the front) lives at
      ``self._buffer[(self._head + i) % capacity]``

    Complexity: ``enqueue`` amortised O(1) (O(n) when it grows), ``dequeue``,
    ``peek``, ``size``, ``is_empty`` O(1).
    """

    def __init__(self) -> None:
        """Create an empty queue."""
        self._buffer: list[T | None] = [None] * INITIAL_CAPACITY
        self._head = 0
        self._count = 0

    def enqueue(self, value: T) -> None:
        """Add ``value`` at the back. Amortised O(1)."""
        if self._count == len(self._buffer):
            self._grow()
        tail = (self._head + self._count) % len(self._buffer)
        self._buffer[tail] = value
        self._count += 1

    def dequeue(self) -> T:
        """Remove and return the front element. O(1).

        Raises:
            IndexError: if the queue is empty.
        """
        if self._count == 0:
            raise IndexError("dequeue from empty queue")
        value = self._buffer[self._head]
        self._buffer[self._head] = None  # drop the reference so it can be collected
        self._head = (self._head + 1) % len(self._buffer)
        self._count -= 1
        return value  # type: ignore[return-value]

    def peek(self) -> T:
        """Return the front element without removing it. O(1).

        Raises:
            IndexError: if the queue is empty.
        """
        if self._count == 0:
            raise IndexError("peek at empty queue")
        return self._buffer[self._head]  # type: ignore[return-value]

    def size(self) -> int:
        """Return the number of queued elements. O(1)."""
        return self._count

    def is_empty(self) -> bool:
        """Return ``True`` when the queue holds no elements. O(1)."""
        return self._count == 0

    def capacity(self) -> int:
        """Return the current buffer length (for teaching and tests). O(1)."""
        return len(self._buffer)

    def to_list(self) -> list[T]:
        """Return the elements front to back as a new list. O(n)."""
        cap = len(self._buffer)
        return [self._buffer[(self._head + i) % cap] for i in range(self._count)]  # type: ignore[misc]

    def __len__(self) -> int:
        """Support ``len(queue)``."""
        return self._count

    def __repr__(self) -> str:
        """Debug view, front to back."""
        return f"Queue(front->back={self.to_list()!r})"

    def _grow(self) -> None:
        """Double the buffer and unroll the wrapped segment so ``head`` becomes 0. O(n)."""
        old_cap = len(self._buffer)
        bigger: list[T | None] = [None] * (old_cap * 2)
        for i in range(self._count):
            # Read in logical (FIFO) order, not physical order: this is the fix
            # for the classic "wrap then grow scrambles the queue" bug.
            bigger[i] = self._buffer[(self._head + i) % old_cap]
        self._buffer = bigger
        self._head = 0


def main() -> None:
    """Show FIFO order on the circular-buffer queue, wrap-around and growth, then the deque.

    Run from ``dsa/python``::

        python3 -m datastructures.queue.circular_queue
    """
    # Imported here so that importing this module never pulls in the variant.
    from datastructures.queue.deque import Deque

    print("== Queue (circular buffer) ==")
    queue: Queue[int] = Queue()
    for value in (1, 2, 3):
        queue.enqueue(value)
    print(f"enqueue 1, 2, 3 -> {queue.to_list()} (size {queue.size()}, capacity {queue.capacity()})")
    print(f"peek() -> {queue.peek()}, dequeue() -> {queue.dequeue()} (first in, first out)")
    # The head has moved forward, so these writes wrap around to the start of the buffer
    # and the last one forces a grow that has to unroll the wrapped elements in order.
    for value in (4, 5, 6):
        queue.enqueue(value)
    print(f"enqueue 4, 5, 6 -> {queue.to_list()} (capacity {queue.capacity()})")
    while not queue.is_empty():
        queue.dequeue()
    print(f"dequeue until empty -> {queue.to_list()}, is_empty() -> {queue.is_empty()}")
    try:
        queue.dequeue()
    except IndexError as error:
        print(f"dequeue() on empty queue -> error: {error}")

    print("== Deque ==")
    deque: Deque[int] = Deque()
    deque.push_back(2)
    deque.push_back(3)
    deque.push_front(1)
    print(f"push_back 2, push_back 3, push_front 1 -> {deque.to_list()}")
    print(
        f"peek_front() -> {deque.peek_front()}, peek_back() -> {deque.peek_back()}, "
        f"get(1) -> {deque.get(1)}"
    )
    print(f"pop_front() -> {deque.pop_front()}, pop_back() -> {deque.pop_back()}, now {deque.to_list()}")
    try:
        deque.get(5)
    except IndexError as error:
        print(f"get(5) -> error: {error}")


if __name__ == "__main__":
    main()
