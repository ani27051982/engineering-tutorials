"""Golden-file assertions: compare JSON-able data with tests/regression/golden/<name>.json.

Author: Animesh Kumar Dubey

Golden files are rewritten only when GOLDEN_UPDATE=1 is set (`make golden`); review the
diff before committing. Keys are sorted so dict ordering never causes a false diff.
"""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

GOLDEN_DIR = Path(__file__).parent / "regression" / "golden"


def canonical(data: Any) -> str:
    return json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"


def assert_golden(name: str, data: Any) -> None:
    path = GOLDEN_DIR / f"{name}.json"
    actual = canonical(data)
    if os.environ.get("GOLDEN_UPDATE") == "1":
        path.write_text(actual, encoding="utf-8")
        return
    assert path.exists(), f"missing golden file {path.name}; run `make golden` and review it"
    expected = path.read_text(encoding="utf-8")
    assert json.loads(actual) == json.loads(expected), f"{path.name} differs; if intended, run `make golden`"
