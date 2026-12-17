"""A doubly linked list: every node links to both its neighbours.

The second link buys O(1) removal at *both* ends (the singly list needs O(n) for
``pop_back``) and lets index-based operations walk from whichever end is
nearer. The price is one more pointer per node and twice as many links to keep
consistent on every insert and remove.

Invariants (checked by the unit tests after every operation):

* ``head is None`` if and only if ``tail is None`` if and only if ``size == 0``;
* ``head.prev is None`` and ``tail.next is None``;
* for every node ``n`` with a successor: ``n.next.prev is n``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Generic, TypeVar

T = TypeVar("T")


@dataclass(eq=False)
class _DNode(Generic[T]):
    """One cell: a value plus links to the previous and next cells (``None`` at the ends).

    ``eq=False`` keeps identity comparison: two nodes holding equal values are
    still different nodes, and a recursive ``__eq__`` over a cycle of
    ``prev``/``next`` links would never terminate.
    """

    value: T
    prev: _DNode[T] | None = None
    next: _DNode[T] | None = None


class DoublyLinkedList(Generic[T]):
    """Doubly linked list with ``head`` and ``tail`` pointers and a size counter.

    Indices are 0-based; negative indices are errors (no Python-style "from the end").

    Complexity:

    * ``push_front``, ``push_back``, ``pop_front``, ``pop_back``, ``peek_front``,
      ``peek_back``, ``size``: O(1);
    * ``get``, ``insert``, ``remove_at``: O(min(i, n - i)), walking from the nearer end;
    * ``find``, ``remove``, ``reverse``, ``to_list``, ``to_list_reverse``: O(n).
    """

    def __init__(self) -> None:
        """Create an empty list."""
        self._head: _DNode[T] | None = None
        self._tail: _DNode[T] | None = None
        self._size = 0

    # ------------------------------------------------------------------ ends
    def push_front(self, value: T) -> None:
        """Insert ``value`` before the first element. O(1)."""
        node = _DNode(value, None, self._head)
        if self._head is None:
            self._tail = node  # empty list: the new node is both ends
        else:
            self._head.prev = node
        self._head = node
        self._size += 1

    def push_back(self, value: T) -> None:
        """Append ``value`` after the last element. O(1)."""
        node = _DNode(value, self._tail, None)
        if self._tail is None:
            self._head = node
        else:
            self._tail.next = node
        self._tail = node
        self._size += 1

    def pop_front(self) -> T:
        """Remove and return the first element. O(1).

        Raises:
            IndexError: if the list is empty.
        """
        if self._head is None:
            raise IndexError("pop_front on empty list")
        node = self._head
        self._unlink(node)
        return node.value

    def pop_back(self) -> T:
        """Remove and return the last element. O(1): the tail knows its predecessor.

        Raises:
            IndexError: if the list is empty.
        """
        if self._tail is None:
            raise IndexError("pop_back on empty list")
        node = self._tail
        self._unlink(node)
        return node.value

    def peek_front(self) -> T:
        """Return the first element without removing it. O(1).

        Raises:
            IndexError: if the list is empty.
        """
        if self._head is None:
            raise IndexError("peek_front on empty list")
        return self._head.value

    def peek_back(self) -> T:
        """Return the last element without removing it. O(1).

        Raises:
            IndexError: if the list is empty.
        """
        if self._tail is None:
            raise IndexError("peek_back on empty list")
        return self._tail.value

    # --------------------------------------------------------------- indices
    def get(self, index: int) -> T:
        """Return the element at ``index``. O(min(i, n - i)).

        Raises:
            IndexError: unless ``0 <= index < size``.
        """
        return self._node_at(index).value

    def insert(self, index: int, value: T) -> None:
        """Insert ``value`` so that afterwards ``get(index) == value``. O(min(i, n - i)).

        ``index == size`` appends.

        Raises:
            IndexError: unless ``0 <= index <= size``.
        """
        if not 0 <= index <= self._size:
            raise IndexError(f"insert index {index} out of range for size {self._size}")
        if index == 0:
            self.push_front(value)
            return
        if index == self._size:
            self.push_back(value)
            return
        after = self._node_at(index)  # the node that will follow the new one
        before = after.prev
        assert before is not None  # index > 0, so `after` is not the head
        node = _DNode(value, before, after)
        # Four links change: two on the new node (set above) and one on each
        # neighbour. Forgetting `after.prev` breaks backward walks only, which
        # is why to_list_reverse() is in every test.
        before.next = node
        after.prev = node
        self._size += 1

    def remove_at(self, index: int) -> T:
        """Remove and return the element at ``index``. O(min(i, n - i)).

        Raises:
            IndexError: unless ``0 <= index < size``.
        """
        node = self._node_at(index)
        self._unlink(node)
        return node.value

    # ---------------------------------------------------------------- values
    def find(self, value: T) -> int:
        """Return the index of the first element equal to ``value``, or -1. O(n)."""
        for index, current in enumerate(self):
            if current == value:
                return index
        return -1

    def remove(self, value: T) -> bool:
        """Remove the FIRST element equal to ``value``. O(n).

        Returns:
            ``True`` if an element was removed, ``False`` if none matched.
        """
        node = self._head
        while node is not None:
            if node.value == value:
                self._unlink(node)
                return True
            node = node.next
        return False

    def reverse(self) -> None:
        """Reverse in place: swap ``prev``/``next`` of every node, then swap head and tail. O(n)."""
        node = self._head
        while node is not None:
            node.prev, node.next = node.next, node.prev
            node = node.prev  # the old `next`, after the swap
        self._head, self._tail = self._tail, self._head

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return self._size

    def to_list(self) -> list[T]:
        """Return the values head to tail, walking ``next`` links. O(n)."""
        return list(self)

    def to_list_reverse(self) -> list[T]:
        """Return the values tail to head, walking ``prev`` links. O(n).

        This is the only way to observe the ``prev`` links from outside, so the
        tests use it to catch half-updated links.
        """
        out: list[T] = []
        node = self._tail
        while node is not None:
            out.append(node.value)
            node = node.prev
        return out

    def __iter__(self) -> Iterator[T]:
        """Iterate head to tail."""
        node = self._head
        while node is not None:
            yield node.value
            node = node.next

    def __len__(self) -> int:
        """Support ``len(lst)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view such as ``DoublyLinkedList(1 <-> 2 <-> 3)``."""
        return "DoublyLinkedList(" + " <-> ".join(repr(v) for v in self) + ")"

    # --------------------------------------------------------------- helpers
    def _node_at(self, index: int) -> _DNode[T]:
        """Return the node at ``index``, walking from the nearer end. O(min(i, n - i))."""
        if not 0 <= index < self._size:
            raise IndexError(f"index {index} out of range for size {self._size}")
        if index < self._size // 2:
            node = self._head
            for _ in range(index):
                assert node is not None
                node = node.next
        else:
            node = self._tail
            for _ in range(self._size - 1 - index):
                assert node is not None
                node = node.prev
        assert node is not None
        return node

    def _unlink(self, node: _DNode[T]) -> None:
        """Detach ``node`` from the list, fixing both neighbours and both ends. O(1).

        Removing the only node sets BOTH ``head`` and ``tail`` to ``None``:
        each end is updated from the node's own links, and both links are
        ``None`` for a single node.
        """
        if node.prev is None:
            self._head = node.next
        else:
            node.prev.next = node.next
        if node.next is None:
            self._tail = node.prev
        else:
            node.next.prev = node.prev
        node.prev = node.next = None  # help the garbage collector, avoid stale links
        self._size -= 1
