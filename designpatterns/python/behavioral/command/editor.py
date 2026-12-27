"""Command: turn editor actions into objects so they can be undone and redone.

* ``TextEditor`` is the *receiver*: it knows how to change text.
* ``AppendCommand`` / ``DeleteCommand`` are *commands*: each knows how to do
  and undo one action on the receiver.
* ``CommandHistory`` is the *invoker*: it runs commands and keeps undo/redo stacks.

``Command`` and ``CommandHistory`` know nothing about text, so the same
history can drive any receiver (the integration tests use it on the order
state machine).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Protocol


class Command(Protocol):
    """An undoable action."""

    def execute(self) -> None:
        """Perform the action. Must raise (and change nothing) if it cannot."""
        ...

    def undo(self) -> None:
        """Reverse the effect of the last :meth:`execute`."""
        ...


class TextEditor:
    """Receiver: a minimal text buffer."""

    def __init__(self, text: str = "") -> None:
        """Start with ``text``."""
        self.text = text

    def insert_at_end(self, fragment: str) -> None:
        """Append ``fragment``."""
        self.text += fragment

    def delete_from_end(self, count: int) -> str:
        """Remove up to ``count`` characters from the end and return what was removed."""
        keep = max(0, len(self.text) - count)
        removed = self.text[keep:]
        self.text = self.text[:keep]
        return removed


class AppendCommand:
    """Append text; undo removes exactly that text again."""

    def __init__(self, editor: TextEditor, fragment: str) -> None:
        """Prepare to append ``fragment`` to ``editor``."""
        self._editor = editor
        self._fragment = fragment

    def execute(self) -> None:
        """Append the fragment."""
        self._editor.insert_at_end(self._fragment)

    def undo(self) -> None:
        """Remove the fragment that :meth:`execute` appended."""
        self._editor.delete_from_end(len(self._fragment))


class DeleteCommand:
    """Delete the last ``count`` characters (fewer if the text is shorter)."""

    def __init__(self, editor: TextEditor, count: int) -> None:
        """Prepare to delete ``count`` characters.

        Raises:
            ValueError: if ``count`` is negative.
        """
        if count < 0:
            raise ValueError("count must not be negative")
        self._editor = editor
        self._count = count
        self._removed = ""

    def execute(self) -> None:
        """Delete and remember what was removed, so undo can put it back.

        Remembering the removed text (not just ``count``) matters: deleting 10
        from "abc" removes 3 characters, and undo must restore exactly those 3.
        """
        self._removed = self._editor.delete_from_end(self._count)

    def undo(self) -> None:
        """Re-append the removed text."""
        self._editor.insert_at_end(self._removed)


class CommandHistory:
    """Invoker with undo and redo stacks.

    Invariants: a new command clears the redo stack (it would otherwise redo
    onto a different past); undo/redo on an empty stack is a no-op.
    """

    def __init__(self) -> None:
        """Create an empty history."""
        self._undo: list[Command] = []
        self._redo: list[Command] = []

    def execute(self, command: Command) -> None:
        """Run ``command`` and record it.

        If ``command.execute()`` raises, nothing is recorded and the redo stack
        is kept: a failed command did not change history.
        """
        command.execute()
        self._undo.append(command)
        self._redo.clear()

    def undo(self) -> bool:
        """Undo the most recent command. Returns ``False`` if there was nothing to undo.

        If ``command.undo()`` raises, the command stays on the undo stack.
        """
        if not self._undo:
            return False
        command = self._undo[-1]
        command.undo()
        self._redo.append(self._undo.pop())
        return True

    def redo(self) -> bool:
        """Redo the most recently undone command. Returns ``False`` if there was none.

        If ``command.execute()`` raises, the command stays on the redo stack.
        """
        if not self._redo:
            return False
        command = self._redo[-1]
        command.execute()
        self._undo.append(self._redo.pop())
        return True

    def can_undo(self) -> bool:
        """Return whether :meth:`undo` would do something."""
        return bool(self._undo)

    def can_redo(self) -> bool:
        """Return whether :meth:`redo` would do something."""
        return bool(self._redo)


def main() -> None:
    """Demo: append and delete as command objects, then undo and redo them.

    Run from ``designpatterns/python``::

        python3 -m behavioral.command.editor
    """
    print("== Command (undo/redo editor) ==")
    editor = TextEditor()
    history = CommandHistory()
    history.execute(AppendCommand(editor, "Hello"))
    history.execute(AppendCommand(editor, ", world"))
    print(f"append 'Hello', append ', world' -> {editor.text!r}")
    history.execute(DeleteCommand(editor, 6))
    print(f"delete 6 -> {editor.text!r}")
    history.undo()
    print(f"undo -> {editor.text!r}")
    history.undo()
    print(f"undo -> {editor.text!r}")
    history.redo()
    print(f"redo -> {editor.text!r} (can_redo {history.can_redo()})")
    # A new command after undo clears the redo stack: redo would replay onto a different past.
    history.undo()
    history.execute(AppendCommand(editor, "!"))
    print(f"undo, then append '!' -> {editor.text!r}, can_redo {history.can_redo()}")
    # Deleting more than there is removes what exists; undo restores exactly that.
    history.execute(DeleteCommand(editor, 100))
    print(f"delete 100 (more than the text) -> {editor.text!r}")
    history.undo()
    print(f"undo -> {editor.text!r}")
    print(f"undo on a fresh history -> {CommandHistory().undo()} (nothing to undo)")
    try:
        DeleteCommand(editor, -1)
    except ValueError as exc:
        print(f"DeleteCommand(editor, -1) -> error: {exc}")


if __name__ == "__main__":
    main()
