"""Shared pytest fixtures for the agents lessons.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

import pytest

GOLDEN_DIR = Path(__file__).parent / "regression" / "golden"


def _normalise(data: Any) -> Any:
    # Round-trip through JSON so tuples, enums and pydantic dumps compare like the file.
    return json.loads(json.dumps(data, sort_keys=True, default=str))


@pytest.fixture
def golden():
    """golden(name, data): compare with tests/regression/golden/<name>.json.

    GOLDEN_UPDATE=1 rewrites the file instead (then review the git diff).
    """

    def check(name: str, data: Any) -> None:
        path = GOLDEN_DIR / f"{name}.json"
        actual = _normalise(data)
        if os.environ.get("GOLDEN_UPDATE") == "1":
            path.write_text(json.dumps(actual, indent=2, sort_keys=True, ensure_ascii=False) + "\n", encoding="utf-8")
            return
        assert path.exists(), f"missing golden file {path.name}; run `make golden` and review it"
        expected = json.loads(path.read_text(encoding="utf-8"))
        assert actual == expected, f"{path.name} differs; if the change is intended run `make golden`"

    return check
