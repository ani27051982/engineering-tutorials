"""Regression: every case in fixtures/regression/command.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.command import AppendCommand, CommandHistory, DeleteCommand, TextEditor
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("command")["cases"]


def run_script(ops: list[list[Any]]) -> list[str]:
    """Apply each op and record the editor text after it."""
    editor, history, texts = TextEditor(), CommandHistory(), []
    for op in ops:
        if op[0] == "append":
            history.execute(AppendCommand(editor, op[1]))
        elif op[0] == "delete":
            history.execute(DeleteCommand(editor, op[1]))
        elif op[0] == "undo":
            history.undo()
        elif op[0] == "redo":
            history.redo()
        else:
            raise ValueError(f"unknown op {op[0]!r}")
        texts.append(editor.text)
    return texts


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_command_case(case: dict[str, Any]) -> None:
    assert run_script(case["ops"]) == case["expected"]
