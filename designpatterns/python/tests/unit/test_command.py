"""Unit tests for the Command pattern (behavioral/command).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.command import AppendCommand, CommandHistory, DeleteCommand, TextEditor

pytestmark = pytest.mark.unit


def test_append_and_undo() -> None:
    editor, history = TextEditor(), CommandHistory()
    history.execute(AppendCommand(editor, "Hello"))
    history.execute(AppendCommand(editor, " World"))
    assert editor.text == "Hello World"
    assert history.undo() is True
    assert editor.text == "Hello"


def test_delete_more_than_length_undoes_exactly() -> None:
    editor, history = TextEditor("abc"), CommandHistory()
    history.execute(DeleteCommand(editor, 10))
    assert editor.text == ""
    history.undo()
    assert editor.text == "abc"


def test_redo_reapplies() -> None:
    editor, history = TextEditor(), CommandHistory()
    history.execute(AppendCommand(editor, "ab"))
    history.undo()
    assert history.redo() is True
    assert editor.text == "ab"


def test_undo_and_redo_on_empty_history_are_noops() -> None:
    editor, history = TextEditor("keep"), CommandHistory()
    assert history.undo() is False
    assert history.redo() is False
    assert editor.text == "keep"


def test_new_command_clears_redo() -> None:
    editor, history = TextEditor(), CommandHistory()
    history.execute(AppendCommand(editor, "x"))
    history.undo()
    assert history.can_redo()
    history.execute(AppendCommand(editor, "y"))
    assert not history.can_redo()


def test_failed_command_is_not_recorded() -> None:
    class Failing:
        def execute(self) -> None:
            raise RuntimeError("nope")

        def undo(self) -> None:  # pragma: no cover - never reached
            raise AssertionError

    editor, history = TextEditor(), CommandHistory()
    history.execute(AppendCommand(editor, "a"))
    history.undo()
    with pytest.raises(RuntimeError):
        history.execute(Failing())
    assert not history.can_undo()
    assert history.can_redo()  # a failed command must not wipe redo history


def test_negative_delete_is_rejected() -> None:
    with pytest.raises(ValueError):
        DeleteCommand(TextEditor(), -1)


def test_delete_from_end_returns_removed_text() -> None:
    editor = TextEditor("hello")
    assert editor.delete_from_end(2) == "lo"
    assert editor.text == "hel"
