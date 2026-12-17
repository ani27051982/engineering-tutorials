"""A stable min-priority queue of ``(priority, value)`` pairs, built on ``MinHeap``.

A heap is not stable: two entries with the same priority can come out in any
order, because sifting swaps elements across the tree. Many uses (task
schedulers, event simulations, Dijkstra with deterministic output) want
**FIFO among equal priorities**. The classic fix, also used by the ``heapq``
documentation, is to order by ``(priority, sequence_number)``, where the
sequence number comes from a per-queue counter incremented on every push.
No two entries share a sequence number, so the order is total and the value
itself is never compared (values need not be comparable at all).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Generic, TypeVar

from datastructures.heap.binary_heap import MinHeap

V = TypeVar("V")


class PriorityQueue(Generic[V]):
    """Min-priority queue with FIFO order among equal priorities.

    Entries are stored in a ``MinHeap`` as ``(priority, sequence, value)``
    tuples. ``sequence`` is unique, so tuple comparison never reaches ``value``.

    Complexity: ``push``/``pop`` O(log n), ``peek``/``size``/``is_empty`` O(1),
    ``drain`` O(n log n).
    """

    def __init__(self) -> None:
        """Create an empty queue."""
        self._heap: MinHeap[tuple[int, int, V]] = MinHeap()
        self._next_sequence = 0  # never reset, so FIFO holds across pops and pushes

    def push(self, priority: int, value: V) -> None:
        """Add ``value`` with ``priority`` (smaller = served first). O(log n)."""
        self._heap.push((priority, self._next_sequence, value))
        self._next_sequence += 1

    def pop(self) -> list[int | V]:
        """Remove and return ``[priority, value]`` of the first entry. O(log n).

        Raises:
            IndexError: if the queue is empty.
        """
        priority, _, value = self._heap.pop()
        return [priority, value]

    def peek(self) -> list[int | V]:
        """Return ``[priority, value]`` of the first entry without removing it. O(1).

        Raises:
            IndexError: if the queue is empty.
        """
        priority, _, value = self._heap.peek()
        return [priority, value]

    def drain(self) -> list[list[int | V]]:
        """Pop everything, in service order. O(n log n)."""
        return [self.pop() for _ in range(self._heap.size())]

    def size(self) -> int:
        """Return the number of queued entries. O(1)."""
        return self._heap.size()

    def is_empty(self) -> bool:
        """Return ``True`` when nothing is queued. O(1)."""
        return self._heap.is_empty()

    def __len__(self) -> int:
        """Support ``len(queue)``."""
        return self._heap.size()

    def __repr__(self) -> str:
        """Debug view: the number of queued entries."""
        return f"PriorityQueue(size={self.size()})"
