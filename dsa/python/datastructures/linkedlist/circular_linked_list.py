"""A circular singly linked list that keeps only a ``tail`` pointer.

In a ring the last node links back to the first, so ``tail.next`` *is* the head:
one pointer gives O(1) access to both ends. That makes the ring a natural fit
for round-robin scheduling, rotating a sequence without copying it, and the
Josephus elimination game.

Invariants:

* empty if and only if ``tail is None`` (and ``size == 0``);
* otherwise following ``next`` from ``tail`` visits all ``size`` nodes and
  comes back to ``tail``; a single node points to itself.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Generic, TypeVar

T = TypeVar("T")


@dataclass(eq=False)
class _CNode(Generic[T]):
    """One cell of the ring. ``next`` is never ``None`` once the node is linked in."""

    value: T
    next: _CNode[T] | None = None


class CircularLinkedList(Generic[T]):
    """Circular singly linked list with a single ``tail`` pointer.

    Complexity: ``push_front``, ``push_back``, ``pop_front``, ``peek_front``,
    ``peek_back``, ``size`` O(1); ``rotate(k)`` O(k mod n); ``cycle(m)`` O(m);
    ``find``, ``remove``, ``to_list`` O(n); ``josephus(k)`` O(n * k).
    """

    def __init__(self) -> None:
        """Create an empty ring."""
        self._tail: _CNode[T] | None = None
        self._size = 0

    def push_front(self, value: T) -> None:
        """Insert ``value`` as the new head (right after the tail). O(1)."""
        node = _CNode(value)
        if self._tail is None:
            node.next = node  # a single node is a ring of one
            self._tail = node
        else:
            node.next = self._tail.next
            self._tail.next = node
        self._size += 1

    def push_back(self, value: T) -> None:
        """Append ``value`` as the new tail. O(1).

        The trick: insert at the front, then advance ``tail`` one step. The new
        node sits between the old tail and the old head either way; only the
        label "tail" decides whether it is first or last.
        """
        self.push_front(value)
        assert self._tail is not None
        self._tail = self._tail.next

    def pop_front(self) -> T:
        """Remove and return the head. O(1).

        Raises:
            IndexError: if the ring is empty.
        """
        if self._tail is None:
            raise IndexError("pop_front on empty list")
        head = self._tail.next
        assert head is not None
        if head is self._tail:  # the only node: the ring becomes empty
            self._tail = None
        else:
            self._tail.next = head.next
        self._size -= 1
        return head.value

    def peek_front(self) -> T:
        """Return the head value (``tail.next``). O(1).

        Raises:
            IndexError: if the ring is empty.
        """
        if self._tail is None:
            raise IndexError("peek_front on empty list")
        assert self._tail.next is not None
        return self._tail.next.value

    def peek_back(self) -> T:
        """Return the tail value. O(1).

        Raises:
            IndexError: if the ring is empty.
        """
        if self._tail is None:
            raise IndexError("peek_back on empty list")
        return self._tail.value

    def rotate(self, k: int) -> None:
        """Move the head forward ``k`` steps: ``[1,2,3,4,5]`` rotate 2 gives ``[3,4,5,1,2]``.

        Nothing is copied: only ``tail`` moves, ``k mod size`` steps, so
        ``rotate(10**9)`` is as cheap as ``rotate(10**9 % size)``. O(k mod n).
        A no-op on an empty ring.

        Raises:
            ValueError: if ``k < 0`` (checked even when the ring is empty).
        """
        if k < 0:
            raise ValueError("rotate amount must be >= 0")
        if self._tail is None:
            return
        for _ in range(k % self._size):
            assert self._tail.next is not None
            self._tail = self._tail.next

    def cycle(self, n: int) -> list[T]:
        """Return the first ``n`` values met walking from the head, wrapping around. O(n).

        ``[1,2,3]`` with ``n = 7`` gives ``[1,2,3,1,2,3,1]``; an empty ring gives ``[]``.

        Raises:
            ValueError: if ``n < 0``.
        """
        if n < 0:
            raise ValueError("count must be >= 0")
        out: list[T] = []
        if self._tail is None:
            return out
        node = self._tail.next
        for _ in range(n):
            assert node is not None
            out.append(node.value)
            node = node.next
        return out

    def find(self, value: T) -> int:
        """Return the index (from the head) of the first ``value``, or -1. O(n)."""
        for index, current in enumerate(self):
            if current == value:
                return index
        return -1

    def remove(self, value: T) -> bool:
        """Remove the first occurrence of ``value`` counting from the head. O(n).

        Returns:
            ``True`` if an element was removed, ``False`` if none matched.
        """
        if self._tail is None:
            return False
        prev = self._tail  # the node before the head
        for _ in range(self._size):
            node = prev.next
            assert node is not None
            if node.value == value:
                self._unlink_after(prev)
                return True
            prev = node
        return False

    def josephus(self, k: int) -> list[T]:
        """Eliminate every ``k``-th node and return the values in elimination order.

        Counting starts at the head, which counts as 1; the k-th node is
        removed; counting restarts at the node after it. Values 1..7 with
        ``k = 3`` give ``[3, 6, 2, 7, 5, 1, 4]``. The ring is EMPTY afterwards.
        O(n * k).

        Raises:
            ValueError: if ``k < 1`` (checked even when the ring is empty).
        """
        if k < 1:
            raise ValueError("k must be >= 1")
        out: list[T] = []
        prev = self._tail  # always the node *before* the one counted as 1
        while self._tail is not None:
            assert prev is not None
            for _ in range(k - 1):  # step to the node before the k-th
                assert prev.next is not None
                prev = prev.next
            assert prev.next is not None
            out.append(prev.next.value)
            self._unlink_after(prev)
        return out

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return self._size

    def to_list(self) -> list[T]:
        """Return the values from the head, once round the ring. O(n)."""
        return list(self)

    def __iter__(self) -> Iterator[T]:
        """Iterate once round the ring, starting at the head.

        A ring has no ``None`` to stop at, so we count ``size`` steps instead.
        """
        if self._tail is None:
            return
        node = self._tail.next
        for _ in range(self._size):
            assert node is not None
            yield node.value
            node = node.next

    def __len__(self) -> int:
        """Support ``len(ring)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view such as ``CircularLinkedList(1 -> 2 -> 3 -> ...)``."""
        return "CircularLinkedList(" + " -> ".join(repr(v) for v in self) + " -> ...)"

    def _unlink_after(self, prev: _CNode[T]) -> None:
        """Remove ``prev.next`` from the ring. O(1).

        If the removed node was the tail, ``prev`` (its predecessor) becomes the
        new tail; forgetting that leaves ``tail`` on a detached node. If it was
        the only node, the ring becomes empty.
        """
        node = prev.next
        assert node is not None
        if node is prev:  # a single node points to itself
            self._tail = None
        else:
            prev.next = node.next
            if node is self._tail:
                self._tail = prev
        node.next = None
        self._size -= 1
