"""Integration: the Command tutorial's ``CommandHistory`` drives the memento ``Editor``.

Each command takes a snapshot before it runs and restores it on undo. Undo
then needs no inverse operation per command: the memento does the work,
which is the alternative the command README mentions.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.command import CommandHistory
from behavioral.memento import Editor, Snapshot

pytestmark = pytest.mark.integration


class SnapshotCommand:
    """Base for editor commands whose undo restores a memento."""

    def __init__(self, editor: Editor) -> None:
        self._editor = editor
        self._before: Snapshot | None = None

    def execute(self) -> None:
        before = self._editor.save()
        self._apply()  # raises before anything is recorded
        self._before = before

    def undo(self) -> None:
        assert self._before is not None, "undo before execute"
        self._editor.restore(self._before)

    def _apply(self) -> None:
        raise NotImplementedError


class TypeCommand(SnapshotCommand):
    def __init__(self, editor: Editor, text: str) -> None:
        super().__init__(editor)
        self._text = text

    def _apply(self) -> None:
        self._editor.type(self._text)


class MoveCommand(SnapshotCommand):
    def __init__(self, editor: Editor, position: int) -> None:
        super().__init__(editor)
        self._position = position

    def _apply(self) -> None:
        self._editor.move_to(self._position)


class BackspaceCommand(SnapshotCommand):
    def __init__(self, editor: Editor, count: int) -> None:
        super().__init__(editor)
        self._count = count

    def _apply(self) -> None:
        self._editor.backspace(self._count)


def test_undo_and_redo_through_snapshots() -> None:
    editor, history = Editor(), CommandHistory()
    history.execute(TypeCommand(editor, "world"))
    history.execute(MoveCommand(editor, 0))
    history.execute(TypeCommand(editor, "hello "))
    assert editor.text() == "hello world"
    history.undo()
    assert (editor.text(), editor.cursor()) == ("world", 0)
    history.undo()
    assert (editor.text(), editor.cursor()) == ("world", 5)
    history.redo()
    history.redo()
    assert (editor.text(), editor.cursor()) == ("hello world", 6)


def test_failed_command_is_not_recorded_and_editor_is_unchanged() -> None:
    editor, history = Editor(), CommandHistory()
    history.execute(TypeCommand(editor, "abc"))
    with pytest.raises(ValueError):
        history.execute(MoveCommand(editor, 99))
    assert (editor.text(), editor.cursor()) == ("abc", 3)
    history.undo()
    assert editor.text() == ""
    assert not history.can_undo()


def test_backspace_more_than_available_is_undone_exactly() -> None:
    editor, history = Editor(), CommandHistory()
    history.execute(TypeCommand(editor, "abc"))
    history.execute(BackspaceCommand(editor, 10))
    assert editor.text() == ""
    history.undo()
    assert (editor.text(), editor.cursor()) == ("abc", 3)
