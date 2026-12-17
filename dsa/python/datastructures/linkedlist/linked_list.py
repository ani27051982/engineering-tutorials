"""A singly linked list with both head and tail pointers.

Keeping a ``tail`` pointer makes ``push_back`` O(1). The price is one more
invariant to maintain: whenever the list becomes empty *both* pointers must be
reset, otherwise ``tail`` keeps pointing at a node that is no longer in the list.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Generic, TypeVar

T = TypeVar("T")


@dataclass
class _Node(Generic[T]):
    """One list cell: a value and a link to the next cell (or ``None``)."""

    value: T
    next: _Node[T] | None = None


class LinkedList(Generic[T]):
    """Singly linked list.

    Invariants:

    * ``head is None`` if and only if ``tail is None`` if and only if ``size == 0``.
    * ``tail.next is None`` whenever the list is non-empty.

    Complexity: ``push_front``, ``push_back``, ``pop_front``, ``peek_front``,
    ``size`` O(1). ``pop_back`` O(n) because a singly linked node cannot see its
    predecessor. ``find``, ``remove``, ``reverse``, ``to_list`` O(n).
    """

    def __init__(self) -> None:
        """Create an empty list."""
        self._head: _Node[T] | None = None
        self._tail: _Node[T] | None = None
        self._size = 0

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return self._size

    def push_front(self, value: T) -> None:
        """Insert ``value`` before the first element. O(1)."""
        node = _Node(value, self._head)
        self._head = node
        if self._tail is None:  # list was empty: the new node is also the last one
            self._tail = node
        self._size += 1

    def push_back(self, value: T) -> None:
        """Append ``value`` after the last element. O(1) thanks to the tail pointer."""
        node = _Node(value)
        if self._tail is None:
            self._head = self._tail = node
        else:
            self._tail.next = node
            self._tail = node
        self._size += 1

    def peek_front(self) -> T:
        """Return the first element without removing it. O(1).

        Raises:
            IndexError: if the list is empty.
        """
        if self._head is None:
            raise IndexError("peek_front on empty list")
        return self._head.value

    def pop_front(self) -> T:
        """Remove and return the first element. O(1).

        Raises:
            IndexError: if the list is empty.
        """
        if self._head is None:
            raise IndexError("pop_front on empty list")
        node = self._head
        self._head = node.next
        if self._head is None:  # removed the only node: tail must not dangle
            self._tail = None
        self._size -= 1
        return node.value

    def pop_back(self) -> T:
        """Remove and return the last element. O(n).

        Raises:
            IndexError: if the list is empty.
        """
        if self._head is None:
            raise IndexError("pop_back on empty list")
        if self._head is self._tail:
            value = self._head.value
            self._head = self._tail = None
            self._size = 0
            return value
        # Walk to the node *before* the tail; that is why this is O(n).
        prev = self._head
        while prev.next is not self._tail:
            assert prev.next is not None
            prev = prev.next
        value = self._tail.value  # type: ignore[union-attr]
        prev.next = None
        self._tail = prev
        self._size -= 1
        return value

    def find(self, value: T) -> int:
        """Return the 0-based index of the first element equal to ``value``, or -1. O(n)."""
        for index, current in enumerate(self):
            if current == value:
                return index
        return -1

    def remove(self, value: T) -> bool:
        """Remove the first element equal to ``value``. O(n).

        Returns:
            ``True`` if an element was removed, ``False`` if none matched.
        """
        prev: _Node[T] | None = None
        node = self._head
        while node is not None and node.value != value:
            prev, node = node, node.next
        if node is None:
            return False
        if prev is None:
            self._head = node.next
        else:
            prev.next = node.next
        if node is self._tail:  # removed the last node: move tail back
            self._tail = prev
        self._size -= 1
        return True

    def reverse(self) -> None:
        """Reverse the list in place by flipping every ``next`` pointer. O(n), O(1) extra space."""
        prev: _Node[T] | None = None
        node = self._head
        self._tail = self._head  # the old head becomes the new tail
        while node is not None:
            following = node.next
            node.next = prev
            prev, node = node, following
        self._head = prev

    def to_list(self) -> list[T]:
        """Return the elements, front to back, as a new Python list. O(n)."""
        return list(self)

    def __iter__(self) -> Iterator[T]:
        """Iterate front to back."""
        node = self._head
        while node is not None:
            yield node.value
            node = node.next

    def __len__(self) -> int:
        """Support ``len(lst)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view such as ``LinkedList(1 -> 2 -> 3)``."""
        return "LinkedList(" + " -> ".join(repr(v) for v in self) + ")"
