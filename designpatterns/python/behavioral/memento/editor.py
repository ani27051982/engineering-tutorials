"""Memento: save and restore an editor's state without exposing it.

* ``Editor`` is the *originator*: it alone creates snapshots of itself and
  knows how to read them back.
* ``Snapshot`` is the *memento*: an opaque, immutable token.
* ``History`` is the *caretaker*: an undo stack of bounded size. It stores
  and returns snapshots but never looks inside them.

Python has no truly private fields. The snapshot is opaque by convention, made
explicit: its only slot is name-mangled, it has no public attributes, and
``__setattr__``/``__delattr__`` refuse changes after construction. Only this
module's ``_state_of`` reads it, and only ``Editor`` calls that.

Behaviour matches ``fixtures/regression/memento.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from typing import Generic, NoReturn, TypeVar

S = TypeVar("S")


class EmptyHistoryError(LookupError):
    """Raised by ``History.pop`` when nothing was saved."""


class Snapshot:
    """An opaque record of an editor's text and cursor.

    There is deliberately no public way to read or change what it holds.
    """

    __slots__ = ("__state",)

    def __init__(self, owner: Editor, text: str, cursor: int) -> None:
        """Only ``Editor.save`` should call this."""
        # object.__setattr__ bypasses our own __setattr__, which forbids writes.
        object.__setattr__(self, "_Snapshot__state", (owner, text, cursor))

    def __setattr__(self, name: str, value: object) -> NoReturn:
        """Refuse every write: a memento must never change after it is taken."""
        raise AttributeError("Snapshot is immutable")

    def __delattr__(self, name: str) -> NoReturn:
        """Refuse deletes for the same reason."""
        raise AttributeError("Snapshot is immutable")

    def __repr__(self) -> str:
        """Say what it is without revealing the contents."""
        return "<Snapshot>"


def _state_of(snapshot: Snapshot) -> tuple[Editor, str, int]:
    """Read a snapshot. Module-private: the caretaker has no reason to call it."""
    return snapshot._Snapshot__state  # type: ignore[attr-defined,no-any-return]


class Editor:
    """The originator: a text buffer with a cursor."""

    def __init__(self) -> None:
        """Start empty with the cursor at 0."""
        self._text = ""
        self._cursor = 0

    def text(self) -> str:
        """Return the current text."""
        return self._text

    def cursor(self) -> int:
        """Return the cursor position (0 = before the first character)."""
        return self._cursor

    def type(self, s: str) -> None:
        """Insert ``s`` at the cursor and move the cursor past it."""
        self._text = self._text[: self._cursor] + s + self._text[self._cursor :]
        self._cursor += len(s)

    def move_to(self, position: int) -> None:
        """Put the cursor at ``position``.

        Raises:
            ValueError: unless ``0 <= position <= len(text)``; nothing changes then.
        """
        if not 0 <= position <= len(self._text):
            raise ValueError(f"position {position} is outside 0..{len(self._text)}")
        self._cursor = position

    def backspace(self, count: int) -> None:
        """Delete up to ``count`` characters before the cursor.

        Raises:
            ValueError: if ``count`` is negative.
        """
        if count < 0:
            raise ValueError(f"count must not be negative: {count}")
        start = max(0, self._cursor - count)
        self._text = self._text[:start] + self._text[self._cursor :]
        self._cursor = start

    def save(self) -> Snapshot:
        """Capture text and cursor. Strings are immutable, so later edits cannot reach the copy."""
        return Snapshot(self, self._text, self._cursor)

    def restore(self, snapshot: Snapshot) -> None:
        """Put text and cursor back exactly as they were when ``snapshot`` was taken.

        Raises:
            ValueError: if the snapshot was taken from another editor.
        """
        owner, text, cursor = _state_of(snapshot)
        if owner is not self:
            raise ValueError("snapshot belongs to a different editor")
        self._text, self._cursor = text, cursor


class History(Generic[S]):
    """The caretaker: a bounded undo stack of opaque snapshots.

    It is generic over the snapshot type and only pushes and pops, so it
    works for any originator and cannot depend on what a snapshot holds.
    """

    def __init__(self, max_size: int) -> None:
        """Keep at most ``max_size`` snapshots.

        Raises:
            ValueError: if ``max_size`` is less than 1.
        """
        if max_size < 1:
            raise ValueError(f"max_size must be at least 1: {max_size}")
        # A deque with maxlen discards from the left (the oldest end) when a
        # push would exceed the bound, which is exactly the rule we want.
        self._stack: deque[S] = deque(maxlen=max_size)

    def push(self, snapshot: S) -> None:
        """Store ``snapshot``; when full, forget the *oldest* one (never the newest)."""
        self._stack.append(snapshot)

    def pop(self) -> S:
        """Remove and return the newest snapshot.

        Raises:
            EmptyHistoryError: if nothing is saved.
        """
        if not self._stack:
            raise EmptyHistoryError("nothing to restore: the history is empty")
        return self._stack.pop()

    def size(self) -> int:
        """Return how many snapshots are stored."""
        return len(self._stack)

    def is_empty(self) -> bool:
        """Return whether nothing is stored."""
        return not self._stack


def main() -> None:
    """Demo: save snapshots into a bounded History, undo edits, and the error paths.

    Run from ``designpatterns/python``::

        python3 -m behavioral.memento.editor
    """
    print("== Memento (editor snapshots) ==")
    editor = Editor()
    history: History[Snapshot] = History(max_size=2)
    for word in ("Hello", " big", " world"):
        history.push(editor.save())  # snapshot BEFORE each change
        editor.type(word)
        print(f"save, type {word!r} -> {editor.text()!r} (cursor {editor.cursor()}, history {history.size()})")
    editor.move_to(5)
    editor.backspace(2)
    print(f"move_to(5), backspace(2) -> {editor.text()!r} (cursor {editor.cursor()})")
    # The caretaker only holds opaque tokens; it cannot read them.
    newest = history.pop()
    print(f"pop() -> {newest!r} (opaque to the caretaker)")
    editor.restore(newest)
    print(f"restore it (undo ' world' and the backspace) -> {editor.text()!r} (cursor {editor.cursor()})")
    editor.restore(history.pop())
    print(f"pop() and restore again -> {editor.text()!r} (cursor {editor.cursor()})")
    # max_size=2 dropped the oldest snapshot (the empty editor), so nothing is left.
    try:
        history.pop()
    except EmptyHistoryError as exc:
        print(f"pop() a third time -> error: {exc}")
    try:
        editor.restore(Editor().save())
    except ValueError as exc:
        print(f"restore another editor's snapshot -> error: {exc}")
    try:
        editor.move_to(99)
    except ValueError as exc:
        print(f"move_to(99) -> error: {exc}")


if __name__ == "__main__":
    main()
