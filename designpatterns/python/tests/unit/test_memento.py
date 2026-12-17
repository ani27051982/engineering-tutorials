"""Unit tests for the Memento pattern (behavioral/memento).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.memento import Editor, EmptyHistoryError, History, Snapshot

pytestmark = pytest.mark.unit


def test_type_inserts_at_cursor() -> None:
    editor = Editor()
    editor.type("held")
    editor.move_to(2)
    editor.type("LLO WOR")
    assert editor.text() == "heLLO WORld"
    assert editor.cursor() == 9


def test_move_to_bounds() -> None:
    editor = Editor()
    editor.type("abc")
    editor.move_to(0)
    editor.move_to(3)
    for bad in (-1, 4):
        with pytest.raises(ValueError):
            editor.move_to(bad)
    assert editor.cursor() == 3


def test_backspace_deletes_before_cursor_and_clamps() -> None:
    editor = Editor()
    editor.type("abcdef")
    editor.move_to(4)
    editor.backspace(2)
    assert (editor.text(), editor.cursor()) == ("abef", 2)
    editor.backspace(10)
    assert (editor.text(), editor.cursor()) == ("ef", 0)
    with pytest.raises(ValueError):
        editor.backspace(-1)


def test_save_and_restore_round_trip() -> None:
    editor = Editor()
    editor.type("Hello")
    editor.move_to(1)
    snap = editor.save()
    editor.type("XYZ")
    editor.restore(snap)
    assert (editor.text(), editor.cursor()) == ("Hello", 1)


def test_snapshot_from_another_editor_is_rejected() -> None:
    a, b = Editor(), Editor()
    a.type("mine")
    with pytest.raises(ValueError):
        b.restore(a.save())
    assert b.text() == ""


def test_snapshot_is_opaque_and_immutable() -> None:
    editor = Editor()
    editor.type("secret")
    snap = editor.save()
    public = [name for name in dir(snap) if not name.startswith("_")]
    assert public == []
    assert "secret" not in repr(snap)
    with pytest.raises(AttributeError):
        snap.text = "hacked"  # type: ignore[attr-defined]
    with pytest.raises(AttributeError):
        del snap._Snapshot__state  # type: ignore[attr-defined]
    editor.type("!")
    editor.restore(snap)
    assert editor.text() == "secret"


def test_history_is_lifo_and_bounded() -> None:
    history: History[Snapshot] = History(2)
    editor = Editor()
    snaps = []
    for word in ("a", "b", "c"):
        editor.type(word)
        snaps.append(editor.save())
        history.push(snaps[-1])
    assert history.size() == 2
    assert history.pop() is snaps[2]
    assert history.pop() is snaps[1]  # snaps[0] was dropped as the oldest
    assert history.is_empty()


def test_pop_on_empty_history_is_an_error() -> None:
    with pytest.raises(EmptyHistoryError):
        History[Snapshot](1).pop()


def test_history_rejects_size_below_one() -> None:
    with pytest.raises(ValueError):
        History[Snapshot](0)


def test_history_is_generic_and_never_inspects_its_items() -> None:
    history: History[object] = History(3)
    token = object()  # anything opaque works: the caretaker only stores it
    history.push(token)
    assert history.pop() is token
