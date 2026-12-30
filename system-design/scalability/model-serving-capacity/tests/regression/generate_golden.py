"""Write the golden files again: ``make golden`` (or ``python -m tests.regression.generate_golden [name ...]``).

Run it only when a change of behaviour is intended, then review the JSON diff.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

from serving.scenarios import SCENARIOS

GOLDEN_DIR = Path(__file__).parent / "golden"


def main(names: list[str]) -> None:
    """Write one ``golden/<scenario>.json`` for each name, or for all."""
    GOLDEN_DIR.mkdir(exist_ok=True)
    for name in names or SCENARIOS:
        path = GOLDEN_DIR / f"{name}.json"
        path.write_text(json.dumps(SCENARIOS[name](), indent=1, sort_keys=True) + "\n")
        print(f"wrote {path.name}")


if __name__ == "__main__":
    main(sys.argv[1:])
