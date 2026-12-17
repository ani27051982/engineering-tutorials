"""Look up one fixture case by name, for the CORE named bug-regression tests. Not a test module.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from tests.support import load_fixture


def core_named_case(fixture: str, key: str, name: str) -> dict[str, Any]:
    """Return the case called ``name`` under ``key`` in ``algorithms/<fixture>.json``.

    Raises:
        LookupError: if no such case exists (the named test would otherwise test nothing).
    """
    for case in load_fixture(f"algorithms/{fixture}.json")[key]:
        if case["name"] == name:
            result: dict[str, Any] = case
            return result
    raise LookupError(f"{fixture}.json {key}: no case named {name!r}")
