"""Golden-file assertions shared by the regression suite.

Author: Animesh Kumar Dubey

``assert_golden("name", data)`` compares ``data`` with
``tests/regression/golden/name.json``. Files are only (re)written when the
environment variable ``GOLDEN_UPDATE=1`` is set; a missing file is a failure, so a
forgotten golden can never pass silently.
"""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

GOLDEN_DIR = Path(__file__).resolve().parents[1] / "regression" / "golden"


def _canonical(data: Any) -> str:
    return json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"


def assert_golden(name: str, data: Any) -> None:
    path = GOLDEN_DIR / f"{name}.json"
    text = _canonical(data)
    if os.environ.get("GOLDEN_UPDATE") == "1":
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        return
    assert path.exists(), f"missing golden file {path}; run with GOLDEN_UPDATE=1 and review the diff"
    expected = path.read_text(encoding="utf-8")
    assert json.loads(text) == json.loads(expected), f"{name} differs from {path} (GOLDEN_UPDATE=1 rewrites it)"
