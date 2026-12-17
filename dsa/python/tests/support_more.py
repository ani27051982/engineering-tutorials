"""Helpers for the "more algorithms" fixture tests (DP/greedy/backtracking/... part).

Kept separate from :mod:`tests.support` so that file never needs editing. Read-only for
other parts.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from tests.support import ERROR, assert_same


def expect(call: Callable[[], object], expected: object, context: str) -> None:
    """Run ``call()`` and check it against a fixture value.

    ``"error"`` means the call must raise ``ValueError`` (every error in these lessons is a
    bad argument); anything else is compared JSON-strictly with :func:`assert_same`.
    """
    if expected == ERROR:
        with pytest.raises(ValueError):
            call()
    else:
        assert_same(call(), expected, context)


def case_id(case: dict[str, Any]) -> str:
    """Test id for a fixture case: its ``name`` if it has one, else a short dump of its inputs."""
    if "name" in case:
        return str(case["name"])
    inputs = {k: v for k, v in case.items() if k not in {"expected", "length", "substring", "gcd", "lcm"}}
    text = ",".join(f"{k}={v!r}" for k, v in inputs.items())
    return text if len(text) <= 60 else text[:57] + "..."
