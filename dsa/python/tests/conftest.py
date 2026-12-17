"""Suite hygiene shared by every test.

Each test must carry exactly one suite marker (``unit``, ``integration`` or
``regression``) and that marker must match the suite folder it lives under
(``tests/<suite>/...``, at any depth). This keeps ``make test-unit`` and
friends honest: a forgotten ``pytestmark`` fails loudly instead of silently
dropping the file from its suite.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from pathlib import Path

import pytest

SUITES = ("unit", "integration", "regression")
TESTS_DIR = Path(__file__).resolve().parent


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    """Reject tests whose suite marker is missing, duplicated or under the wrong suite folder."""
    problems: list[str] = []
    for item in items:
        marks = [m.name for m in item.iter_markers() if m.name in SUITES]
        path = Path(str(item.fspath)).resolve()
        # tests/unit/algorithms/sorting/test_x.py -> "unit"
        suite = path.relative_to(TESTS_DIR).parts[0] if path.is_relative_to(TESTS_DIR) else path.parent.name
        if len(marks) != 1 or marks[0] != suite:
            problems.append(f"{item.nodeid}: markers {marks}, suite folder {suite!r}")
    if problems:
        raise pytest.UsageError("bad suite markers:\n" + "\n".join(problems))
