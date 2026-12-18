"""Helpers shared by the test suites.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from pathlib import Path
from typing import Any

from lc_testing.golden import check_golden

GOLDEN_DIR = Path(__file__).resolve().parent / "regression" / "golden"


def assert_golden(name: str, data: Any) -> None:
    """Compare with ``tests/regression/golden/<name>.json``; ``GOLDEN_UPDATE=1`` rewrites it."""
    check_golden(GOLDEN_DIR / f"{name}.json", data)
