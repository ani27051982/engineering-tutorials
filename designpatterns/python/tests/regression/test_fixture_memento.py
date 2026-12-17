"""Regression: every case in fixtures/regression/memento.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.memento import Editor, EmptyHistoryError, History, Snapshot
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("memento")["cases"]


def run_case(max_history: int, ops: list[list[Any]]) -> list[Any]:
    """Apply editor and history ops; see the contract for each op's result."""
    editor, history = Editor(), History[Snapshot](max_history)
    out: list[Any] = []
    for op in ops:
        try:
            if op[0] == "type":
                out.append(editor.type(op[1]))
            elif op[0] == "move":
                out.append(editor.move_to(op[1]))
            elif op[0] == "backspace":
                out.append(editor.backspace(op[1]))
            elif op[0] == "save":
                history.push(editor.save())
                out.append(history.size())
            elif op[0] == "undo":
                out.append(editor.restore(history.pop()))
            elif op[0] == "text":
                out.append(editor.text())
            elif op[0] == "cursor":
                out.append(editor.cursor())
            elif op[0] == "history_size":
                out.append(history.size())
            else:
                raise AssertionError(f"unknown op {op[0]!r}")
        except (ValueError, EmptyHistoryError):
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_memento_case(case: dict[str, Any]) -> None:
    assert run_case(case["max_history"], case["ops"]) == case["expected"]
