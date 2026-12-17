"""A last-in, first-out stack.

The top of the stack is the *end* of a Python list, because appending to and
popping from the end of a list are O(1) while the front is O(n).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Generic, TypeVar

T = TypeVar("T")


class Stack(Generic[T]):
    """LIFO stack. All operations are O(1) (``push`` amortised).

    Invariant: ``self._items[-1]`` is the top; the bottom is ``self._items[0]``.
    """

    def __init__(self) -> None:
        """Create an empty stack."""
        self._items: list[T] = []

    def push(self, value: T) -> None:
        """Put ``value`` on top. Amortised O(1)."""
        self._items.append(value)

    def pop(self) -> T:
        """Remove and return the top element. O(1).

        Raises:
            IndexError: if the stack is empty.
        """
        if not self._items:
            raise IndexError("pop from empty stack")
        return self._items.pop()

    def peek(self) -> T:
        """Return the top element without removing it. O(1).

        Raises:
            IndexError: if the stack is empty.
        """
        if not self._items:
            raise IndexError("peek at empty stack")
        return self._items[-1]

    def size(self) -> int:
        """Return the number of elements. O(1)."""
        return len(self._items)

    def is_empty(self) -> bool:
        """Return ``True`` when the stack holds no elements. O(1)."""
        return not self._items

    def __len__(self) -> int:
        """Support ``len(stack)``."""
        return len(self._items)

    def __repr__(self) -> str:
        """Debug view, bottom to top."""
        return f"Stack(bottom->top={self._items!r})"


def main() -> None:
    """Show LIFO order with push, peek and pop, then the empty-stack error.

    Run from ``dsa/python``::

        python3 -m datastructures.stack.stack
    """
    print("== Stack ==")
    stack: Stack[str] = Stack()
    for value in ("a", "b", "c"):
        stack.push(value)
    print(f"push a, b, c -> {stack!r} (size {stack.size()})")
    # peek looks at the top without removing it; pop removes it.
    print(f"peek() -> {stack.peek()!r}")
    print(f"pop() -> {stack.pop()!r}, pop() -> {stack.pop()!r} (last in, first out)")
    print(f"pop() -> {stack.pop()!r}, is_empty() -> {stack.is_empty()}")
    try:
        stack.pop()
    except IndexError as error:
        print(f"pop() on empty stack -> error: {error}")


if __name__ == "__main__":
    main()
