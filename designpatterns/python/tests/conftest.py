"""Shared pytest configuration.

Every test must carry exactly one suite marker, and that marker must match the
folder the test lives in (``tests/unit`` -> ``unit``). Without this check a test
that forgot its ``pytestmark`` would silently never run under ``make test-*``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from pathlib import Path

import pytest

SUITES = ("unit", "integration", "regression")


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    """Fail collection when a test's marker does not match its folder."""
    problems: list[str] = []
    for item in items:
        suite_dir = Path(str(item.fspath)).parent.name
        marks = {m.name for m in item.iter_markers() if m.name in SUITES}
        if marks != {suite_dir}:
            problems.append(f"{item.nodeid}: markers {sorted(marks)} but folder is {suite_dir!r}")
    if problems:
        raise pytest.UsageError("Suite marker mismatch:\n" + "\n".join(problems))
