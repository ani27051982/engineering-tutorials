"""Golden (snapshot) files: pin outputs and rendered prompts, update them only on purpose.

Author: Animesh Kumar Dubey

A golden test compares today's output with a reviewed JSON file in the repo. It catches the
changes nobody meant to make: a prompt edit that drops an instruction, a splitter upgrade that
moves chunk boundaries, a parser that now strips a field. Rules that keep goldens useful:

* Only pin deterministic data: no run ids, message ids, timestamps or library versions.
* Rewrite them only with an explicit flag (``GOLDEN_UPDATE=1``) and review the diff like code.
* A missing golden is a failure, not an automatic write, so CI never "passes" by creating one.
"""

from __future__ import annotations

import json
import os
from collections.abc import Sequence
from pathlib import Path
from typing import Any

from langchain_core.messages import BaseMessage
from langchain_core.prompts import BasePromptTemplate


def update_requested() -> bool:
    return os.environ.get("GOLDEN_UPDATE") == "1"


def canonical(data: Any) -> str:
    """Stable JSON text: sorted keys, two-space indent, trailing newline, UTF-8 kept readable."""
    return json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"


class GoldenMismatch(AssertionError):
    pass


def check_golden(path: Path, data: Any) -> None:
    """Compare ``data`` with the golden file, or rewrite it when ``GOLDEN_UPDATE=1``."""
    actual = canonical(data)
    if update_requested():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(actual, encoding="utf-8")
        return
    if not path.exists():
        raise GoldenMismatch(f"golden file {path.name} is missing; run with GOLDEN_UPDATE=1 and review it")
    expected = path.read_text(encoding="utf-8")
    if expected != actual:
        raise GoldenMismatch(f"{path.name} differs from the current output; if intended, rerun with GOLDEN_UPDATE=1")


def render_messages(messages: Sequence[BaseMessage]) -> list[dict[str, str]]:
    """Messages without ids or metadata: just what the model reads."""
    return [{"type": m.type, "content": m.text} for m in messages]


def prompt_snapshot(prompt: BasePromptTemplate, inputs: dict[str, Any]) -> list[dict[str, str]]:
    """The exact messages a prompt renders for ``inputs``: pin these to review prompt changes."""
    return render_messages(prompt.invoke(inputs).to_messages())
