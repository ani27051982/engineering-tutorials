"""A mutable string buffer with an explicit capacity, like Java's ``StringBuilder``.

Python strings are immutable: ``s += t`` in a loop may copy everything built so
far on every step, O(n^2) in total for n appends (CPython sometimes optimises
this, but you cannot rely on it). A builder keeps characters in a growable
array instead, exactly like the dynamic-array lesson: when an operation needs
more room, the capacity doubles (repeatedly, until it fits), so n appended
characters cost O(n) amortised. Capacity starts at 16 and never shrinks;
``clear`` keeps it, so a reused builder does not reallocate.

In real Python code, collect pieces in a list and call ``"".join(pieces)``
once (or use ``io.StringIO``); this class shows what happens underneath.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: Capacity of a new builder.
INITIAL_CAPACITY = 16


class StringBuilder:
    """Growable character buffer.

    Invariants: ``0 <= length <= capacity == len(buffer)``; the text is
    ``buffer[:length]``; slots at or after ``length`` are ``""``.

    Complexity: ``append`` amortised O(k) for k characters; ``insert`` and
    ``delete`` O(n) (they shift the tail); ``char_at``, ``length``,
    ``capacity`` O(1); ``reverse``, ``to_string`` O(n); ``clear`` O(n) here
    (it blanks the old slots), O(1) if you skip that.
    """

    def __init__(self) -> None:
        """Create an empty builder with capacity 16."""
        self._buffer: list[str] = [""] * INITIAL_CAPACITY
        self._length = 0

    def _ensure_capacity(self, needed: int) -> None:
        """Double the buffer until ``needed`` characters fit. Amortised O(1) per character.

        Every operation that adds characters (``append`` AND ``insert``) must
        call this first.
        """
        capacity = len(self._buffer)
        if needed <= capacity:
            return
        while capacity < needed:
            capacity *= 2
        self._buffer.extend([""] * (capacity - len(self._buffer)))

    def append(self, text: str) -> None:
        """Add ``text`` at the end. Amortised O(len(text))."""
        self._ensure_capacity(self._length + len(text))
        for offset, char in enumerate(text):
            self._buffer[self._length + offset] = char
        self._length += len(text)

    def insert(self, index: int, text: str) -> None:
        """Insert ``text`` before position ``index`` (``index == length`` appends). O(n + k).

        Raises:
            IndexError: unless ``0 <= index <= length``.
        """
        if not 0 <= index <= self._length:
            raise IndexError(f"insert index {index} out of range for length {self._length}")
        k = len(text)
        self._ensure_capacity(self._length + k)
        # Shift the tail right by k, starting from the END so nothing is overwritten.
        for i in range(self._length - 1, index - 1, -1):
            self._buffer[i + k] = self._buffer[i]
        for offset, char in enumerate(text):
            self._buffer[index + offset] = char
        self._length += k

    def delete(self, start: int, end: int) -> None:
        """Remove the half-open range ``[start, end)``. O(n).

        Raises:
            IndexError: unless ``0 <= start <= end <= length``.
        """
        if not 0 <= start <= end <= self._length:
            raise IndexError(f"bad range [{start}, {end}) for length {self._length}")
        removed = end - start
        for i in range(end, self._length):  # shift the tail left
            self._buffer[i - removed] = self._buffer[i]
        for i in range(self._length - removed, self._length):
            self._buffer[i] = ""
        self._length -= removed

    def char_at(self, index: int) -> str:
        """Return the character at ``index`` as a one-character string. O(1).

        Raises:
            IndexError: unless ``0 <= index < length``.
        """
        if not 0 <= index < self._length:
            raise IndexError(f"index {index} out of range for length {self._length}")
        return self._buffer[index]

    def reverse(self) -> None:
        """Reverse the text in place with two pointers. O(n)."""
        left, right = 0, self._length - 1
        while left < right:
            self._buffer[left], self._buffer[right] = self._buffer[right], self._buffer[left]
            left += 1
            right -= 1

    def clear(self) -> None:
        """Empty the builder, keeping its capacity. O(n)."""
        for i in range(self._length):
            self._buffer[i] = ""
        self._length = 0

    def length(self) -> int:
        """Return the number of characters. O(1)."""
        return self._length

    def capacity(self) -> int:
        """Return the buffer size. O(1)."""
        return len(self._buffer)

    def to_string(self) -> str:
        """Return the text as an immutable ``str``. O(n)."""
        return "".join(self._buffer[: self._length])

    def __len__(self) -> int:
        """Support ``len(builder)``."""
        return self._length

    def __str__(self) -> str:
        """Support ``str(builder)``."""
        return self.to_string()

    def __repr__(self) -> str:
        """Debug view: text and capacity."""
        return f"StringBuilder({self.to_string()!r}, capacity={self.capacity()})"
