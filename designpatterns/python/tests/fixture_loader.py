"""Load the shared golden fixtures in ``designpatterns/fixtures/regression``.

The path is resolved relative to the language folder (``../fixtures/regression``)
so the tests work no matter which directory pytest is started from.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

LANGUAGE_DIR = Path(__file__).resolve().parent.parent
FIXTURE_DIR = LANGUAGE_DIR / ".." / "fixtures" / "regression"


def load_fixture(name: str) -> Any:
    """Return the parsed JSON of ``fixtures/regression/<name>.json``."""
    path = (FIXTURE_DIR / f"{name}.json").resolve()
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)
