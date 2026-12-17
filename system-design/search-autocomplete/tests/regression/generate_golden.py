"""Regenerate the golden files: ``make golden`` (or ``python -m tests.regression.generate_golden``).

Run it only when a behaviour change is intended, then review the JSON diff.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
from pathlib import Path

from tests.regression.scenarios import SCENARIOS

GOLDEN_DIR = Path(__file__).parent / "golden"


def main() -> None:
    """Write one ``golden/<scenario>.json`` per scenario."""
    GOLDEN_DIR.mkdir(exist_ok=True)
    for name, scenario in SCENARIOS.items():
        path = GOLDEN_DIR / f"{name}.json"
        path.write_text(json.dumps(scenario(), indent=2, sort_keys=True) + "\n")
        print(f"wrote {path.relative_to(Path.cwd()) if path.is_relative_to(Path.cwd()) else path}")


if __name__ == "__main__":
    main()
