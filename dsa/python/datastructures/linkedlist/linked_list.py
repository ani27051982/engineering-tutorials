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


def main() -> None:
    """Show the singly linked list, then the doubly linked and circular variants.

    Run from ``dsa/python``::

        python3 -m datastructures.linkedlist.linked_list
    """
    # Imported here so that importing this module never pulls in the variants.
    from datastructures.linkedlist.circular_linked_list import CircularLinkedList
    from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList

    print("== Singly linked list ==")
    single: LinkedList[int] = LinkedList()
    for value in (2, 3, 4):
        single.push_back(value)
    single.push_front(1)
    print(f"push_back 2, 3, 4 then push_front 1 -> {single.to_list()} (size {single.size()})")
    print(f"find(3) -> {single.find(3)}, find(9) -> {single.find(9)}")
    print(f"remove(3) -> {single.remove(3)}, now {single.to_list()}")
    single.reverse()
    print(f"reverse() -> {single.to_list()}")
    # pop_back is O(n) here: without a back pointer we must walk to the second-to-last node.
    print(f"pop_front() -> {single.pop_front()}, pop_back() -> {single.pop_back()}, now {single.to_list()}")
    single.pop_front()
    try:
        single.pop_front()
    except IndexError as error:
        print(f"pop_front() on empty list -> error: {error}")

    print("== Doubly linked list ==")
    double: DoublyLinkedList[str] = DoublyLinkedList()
    for letter in ("a", "b", "d"):
        double.push_back(letter)
    double.insert(2, "c")
    print(f"push_back a, b, d then insert(2, 'c') -> {double.to_list()}")
    # prev pointers make the backward walk and pop_back O(1).
    print(f"to_list_reverse() -> {double.to_list_reverse()}")
    print(
        f"pop_back() -> {double.pop_back()!r}, remove_at(0) -> {double.remove_at(0)!r}, "
        f"now {double.to_list()}"
    )
    try:
        double.get(10)
    except IndexError as error:
        print(f"get(10) -> error: {error}")

    print("== Circular linked list ==")
    ring: CircularLinkedList[int] = CircularLinkedList()
    for value in range(1, 6):
        ring.push_back(value)
    print(f"push_back 1..5 -> {ring.to_list()}")
    print(f"cycle(8) -> {ring.cycle(8)} (walking past the tail wraps to the head)")
    ring.rotate(2)
    print(f"rotate(2) -> {ring.to_list()}")
    # josephus consumes the ring: every node is eliminated in turn.
    print(f"josephus(2) -> {ring.josephus(2)} (elimination order), size now {ring.size()}")
    try:
        ring.rotate(-1)
    except ValueError as error:
        print(f"rotate(-1) -> error: {error}")


if __name__ == "__main__":
    main()
